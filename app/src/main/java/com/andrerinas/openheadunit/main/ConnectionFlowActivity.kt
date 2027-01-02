package com.andrerinas.openheadunit.main

import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.app.BaseActivity
import com.andrerinas.openheadunit.connection.carplaynative.wireless.CarPlayWirelessProgressTracker
import com.andrerinas.openheadunit.connection.carplaynative.wireless.CarPlayWirelessStage
import com.andrerinas.openheadunit.connection.carplaynative.wireless.CarPlayWirelessStep
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 车机版魔改：连接流程页。
 *
 * 无线 CarPlay 握手很快，首页只显示当前一步时根本看不清到底连了哪些环节。这里把本次连接
 * 到达过的每一步（带时间、耗时和详情）按完整流程列出来，未到达的步骤保留为灰色待办，
 * 并保留上一次成功/失败连接的完整流程，方便对照是哪一步慢了或卡住了。
 */
class ConnectionFlowActivity : BaseActivity() {

    private lateinit var statusView: TextView
    private lateinit var currentList: LinearLayout
    private lateinit var prevSection: View
    private lateinit var prevList: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_connection_flow)
        statusView = findViewById(R.id.flow_status)
        currentList = findViewById(R.id.flow_current_list)
        prevSection = findViewById(R.id.flow_prev_section)
        prevList = findViewById(R.id.flow_prev_list)
        findViewById<Button>(R.id.flow_close).setOnClickListener { finish() }
        render()
        lifecycleScope.launch {
            launch { CarPlayWirelessProgressTracker.progress.collect { render() } }
            launch { CarPlayWirelessProgressTracker.steps.collect { render() } }
            launch { CarPlayWirelessProgressTracker.lastRun.collect { render() } }
        }
    }

    private fun render() {
        val progress = CarPlayWirelessProgressTracker.progress.value
        val steps = CarPlayWirelessProgressTracker.steps.value
        val lastRun = CarPlayWirelessProgressTracker.lastRun.value
        statusView.text = when {
            progress == null ->
                if (steps.isEmpty()) getString(R.string.connection_flow_empty)
                else getString(R.string.connection_flow_idle)
            progress.stage == CarPlayWirelessStage.FAILED ->
                getString(R.string.connection_flow_status_failed, progress.detail.orEmpty())
            progress.stage == CarPlayWirelessStage.STREAMING ->
                getString(R.string.connection_flow_status_streaming)
            else -> getString(R.string.connection_flow_status_active, getString(progress.stage.label))
        }
        statusView.setTextColor(
            when {
                progress == null -> COLOR_MUTED
                progress.stage == CarPlayWirelessStage.FAILED -> COLOR_FAIL
                progress.stage == CarPlayWirelessStage.STREAMING -> COLOR_DONE
                else -> COLOR_CURRENT
            }
        )

        currentList.removeAllViews()
        val activeStage = progress?.stage
        val lastReached = steps.lastOrNull()?.stage
        for (stage in FLOW_STAGES) {
            val found = steps.lastOrNull { it.stage == stage }
            val state = when {
                found != null && (stage == activeStage && stage != CarPlayWirelessStage.STREAMING) -> STATE_CURRENT
                found != null -> STATE_DONE
                stage == activeStage -> STATE_CURRENT
                else -> STATE_PENDING
            }
            currentList.addView(row(stage, found, steps, state))
        }
        val failure = steps.lastOrNull { it.stage == CarPlayWirelessStage.FAILED }
        if (failure != null) {
            currentList.addView(row(CarPlayWirelessStage.FAILED, failure, steps, STATE_FAILED))
        }
        if (steps.isEmpty()) {
            currentList.addView(hint(getString(R.string.connection_flow_no_attempt)))
        }

        prevSection.visibility = if (lastRun.isEmpty()) View.GONE else View.VISIBLE
        prevList.removeAllViews()
        for (step in lastRun) {
            prevList.addView(row(step.stage, step, lastRun, STATE_DONE))
        }
    }

    private fun row(
        stage: CarPlayWirelessStage,
        step: CarPlayWirelessStep?,
        allSteps: List<CarPlayWirelessStep>,
        state: Int,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, dp(7), 0, dp(7))
        }
        val marker = TextView(this).apply {
            text = when (state) {
                STATE_DONE -> "✓"
                STATE_CURRENT -> "●"
                STATE_FAILED -> "✗"
                else -> "○"
            }
            setTextColor(
                when (state) {
                    STATE_DONE -> COLOR_DONE
                    STATE_CURRENT -> COLOR_CURRENT
                    STATE_FAILED -> COLOR_FAIL
                    else -> COLOR_PENDING
                }
            )
            textSize = 15f
            width = dp(24)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        row.addView(marker)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val title = TextView(this).apply {
            text = getString(stage.label)
            textSize = 15f
            setTextColor(
                when (state) {
                    STATE_PENDING -> COLOR_PENDING_TEXT
                    STATE_FAILED -> COLOR_FAIL
                    else -> COLOR_TEXT
                }
            )
            if (state == STATE_CURRENT) {
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
        }
        col.addView(title)
        val detailText = step?.detail
        if (!detailText.isNullOrBlank()) {
            col.addView(TextView(this).apply {
                text = detailText
                textSize = 13f
                setTextColor(COLOR_MUTED)
                setPadding(0, dp(2), 0, 0)
            })
        }
        if (step != null && state != STATE_PENDING) {
            val firstAt = allSteps.minOfOrNull { it.atMs } ?: step.atMs
            val elapsed = ((step.atMs - firstAt).coerceAtLeast(0L)) / 1000f
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(step.atMs))
            col.addView(TextView(this).apply {
                text = getString(R.string.connection_flow_step_time, time, elapsed)
                textSize = 12f
                setTextColor(COLOR_PENDING_TEXT)
                setPadding(0, dp(1), 0, 0)
            })
        }
        row.addView(col)
        return row
    }

    private fun hint(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(COLOR_MUTED)
        setPadding(0, dp(8), 0, dp(4))
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    companion object {
        private const val STATE_DONE = 0
        private const val STATE_CURRENT = 1
        private const val STATE_PENDING = 2
        private const val STATE_FAILED = 3

        private val COLOR_TEXT = Color.parseColor("#1D1D1F")
        private val COLOR_MUTED = Color.parseColor("#6E6E73")
        private val COLOR_DONE = Color.parseColor("#248A3D")
        private val COLOR_CURRENT = Color.parseColor("#0066CC")
        private val COLOR_FAIL = Color.parseColor("#FF3B30")
        private val COLOR_PENDING = Color.parseColor("#C7C7CC")
        private val COLOR_PENDING_TEXT = Color.parseColor("#AEAEB2")

        /** 无线 CarPlay 的完整步骤顺序，失败单独追加在末尾。 */
        private val FLOW_STAGES = listOf(
            CarPlayWirelessStage.STARTING,
            CarPlayWirelessStage.NETWORK,
            CarPlayWirelessStage.WAITING_FOR_PHONE,
            CarPlayWirelessStage.BLUETOOTH,
            CarPlayWirelessStage.AUTHENTICATED,
            CarPlayWirelessStage.WIFI_SENT,
            CarPlayWirelessStage.PHONE_ON_NETWORK,
            CarPlayWirelessStage.AIRPLAY,
            CarPlayWirelessStage.STREAMING,
        )
    }
}
