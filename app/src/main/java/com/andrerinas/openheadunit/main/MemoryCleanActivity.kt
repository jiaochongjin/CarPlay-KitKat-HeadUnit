package com.andrerinas.openheadunit.main

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.TextView
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.app.BaseActivity
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.MemoryCleanResult
import com.andrerinas.openheadunit.utils.MemoryCleaner
import com.andrerinas.openheadunit.utils.MemoryStats

/**
 * 车机版魔改：内存清理界面。
 *
 * 显示系统总内存 / 已用 / 可用（每 2 秒刷新），提供「一键清理内存」：清掉本应用缓存、按需结束后台
 * 应用进程（保护本应用、蓝牙、电话、SystemUI），并把清理前后的可用内存、释放的缓存与结束后台
 * 应用数量写在页面上，同时记入日志。
 */
class MemoryCleanActivity : BaseActivity() {

    private lateinit var usedLine: TextView
    private lateinit var freeLine: TextView
    private lateinit var bar: ProgressBar
    private lateinit var killBgBox: CheckBox
    private lateinit var cleanButton: Button
    private lateinit var statusView: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var cleaning = false

    private val refreshTask = object : Runnable {
        override fun run() {
            refreshStats()
            handler.postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_memory_clean)
        usedLine = findViewById(R.id.mem_used_line)
        freeLine = findViewById(R.id.mem_free_line)
        bar = findViewById(R.id.mem_bar)
        killBgBox = findViewById(R.id.mem_kill_bg)
        cleanButton = findViewById(R.id.mem_clean_btn)
        statusView = findViewById(R.id.mem_status)
        findViewById<Button>(R.id.mem_close).setOnClickListener { finish() }
        cleanButton.setOnClickListener { runClean() }
        refreshStats()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(refreshTask)
        handler.post(refreshTask)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshTask)
    }

    private fun refreshStats() {
        if (cleaning) return
        val stats = MemoryCleaner.stats(this)
        bindStats(stats)
    }

    private fun bindStats(stats: MemoryStats) {
        usedLine.text = getString(
            R.string.memory_clean_used_line,
            MemoryCleaner.formatBytes(this, stats.usedBytes),
            MemoryCleaner.formatBytes(this, stats.totalBytes),
            stats.usedPercent,
        )
        bar.progress = stats.usedPercent
        freeLine.text = getString(
            R.string.memory_clean_free_line,
            MemoryCleaner.formatBytes(this, stats.availBytes),
            MemoryCleaner.formatBytes(this, MemoryCleaner.cacheBytes(this)),
        )
    }

    private fun runClean() {
        if (cleaning) return
        cleaning = true
        cleanButton.isEnabled = false
        statusView.text = getString(R.string.memory_clean_running)
        val killBackground = killBgBox.isChecked
        Thread({
            val result = try {
                MemoryCleaner.clean(applicationContext, killBackground)
            } catch (e: Exception) {
                AppLog.w("MemoryClean: cleanup failed (${e.javaClass.simpleName}: ${e.message})")
                null
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                cleaning = false
                cleanButton.isEnabled = true
                if (result == null) {
                    statusView.text = getString(R.string.memory_clean_failed)
                } else {
                    onCleaned(result, killBackground)
                }
            }
        }, "memory-clean").start()
    }

    private fun onCleaned(result: MemoryCleanResult, killBackground: Boolean) {
        bindStats(result.after)
        val freed = MemoryCleaner.formatBytes(this, result.cacheBytesFreed)
        val before = MemoryCleaner.formatBytes(this, result.before.availBytes)
        val after = MemoryCleaner.formatBytes(this, result.after.availBytes)
        val text = if (killBackground) {
            getString(R.string.memory_clean_done, freed, result.backgroundEnded.size, before, after)
        } else {
            getString(R.string.memory_clean_done_cache_only, freed, before, after)
        }
        statusView.text = text
        AppLog.i(
            "MemoryClean: cache freed=$freed ended=${result.backgroundEnded.size}/${result.backgroundCandidates} " +
                "background processes (${result.backgroundEnded.joinToString(",")}); " +
                "available $before -> $after; own pss=${MemoryCleaner.formatBytes(this, result.ownPssBytes)} " +
                "total=${MemoryCleaner.formatBytes(this, result.after.totalBytes)}"
        )
    }

    companion object {
        private const val REFRESH_INTERVAL_MS = 2000L
    }
}
