package com.andrerinas.openheadunit.main

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.app.BaseActivity
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.LogExporter
import com.andrerinas.openheadunit.utils.Settings
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 车机版魔改：应用内日志界面。
 *
 * 直接显示 [AppLog] 的内存环形缓冲（最近 2000 行），每秒自动刷新并滚动到最新一行；支持复制到剪贴板、
 * 保存为文本文件（应用外部目录，Android 4.4.2 无需存储权限）、清空。不依赖 logcat、分享面板或文件管理器，
 * 便于原车机上直接查看/带出日志排查问题。
 */
class LogViewActivity : BaseActivity() {

    private lateinit var textView: TextView
    private lateinit var statusView: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var toggleButton: Button
    private val handler = Handler(Looper.getMainLooper())
    private var lastShown: String? = null

    private val refreshTask = object : Runnable {
        override fun run() {
            render(force = false)
            handler.postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_log_view)
        textView = findViewById(R.id.log_text)
        statusView = findViewById(R.id.log_status)
        scrollView = findViewById(R.id.log_scroll)
        toggleButton = findViewById(R.id.log_toggle)
        toggleButton.setOnClickListener { toggleLogging() }
        findViewById<Button>(R.id.log_refresh).setOnClickListener { render(force = true) }
        findViewById<Button>(R.id.log_close).setOnClickListener { finish() }
        findViewById<Button>(R.id.log_copy).setOnClickListener { copyLogs() }
        findViewById<Button>(R.id.log_save).setOnClickListener { saveLogs() }
        findViewById<Button>(R.id.log_clear).setOnClickListener {
            AppLog.clearRingBuffer()
            AppLog.i("LogViewActivity: ring buffer cleared by user")
            render(force = true)
            Toast.makeText(this, R.string.log_viewer_cleared, Toast.LENGTH_SHORT).show()
        }
        render(force = true)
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

    private fun render(force: Boolean) {
        val snapshot = AppLog.recentLogText()
        if (!force && snapshot == lastShown) return
        lastShown = snapshot
        val loggingOn = loggingEnabled()
        toggleButton.text = getString(if (loggingOn) R.string.log_viewer_log_toggle_off else R.string.log_viewer_log_toggle_on)
        textView.text = snapshot.ifEmpty {
            getString(if (loggingOn) R.string.log_viewer_empty_on else R.string.log_viewer_empty_off)
        }
        val lines = if (snapshot.isEmpty()) 0 else snapshot.count { it == '\n' } + 1
        val state = getString(if (loggingOn) R.string.log_viewer_logging_on else R.string.log_viewer_logging_off)
        statusView.text = getString(R.string.log_viewer_status, lines) + " · " + state
        scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
    }

    private fun loggingEnabled(): Boolean =
        Settings(this).exporterLogLevel != LogExporter.LogLevel.SILENT

    /**
     * 车机版魔改：日志默认关闭以省性能，排查连接问题时在这里一键开启/关闭。
     * 开启后写 INFO 级别到内存环形缓冲（界面即可看到），关闭时同时停止文件捕获。
     */
    private fun toggleLogging() {
        val settings = Settings(this)
        val enable = settings.exporterLogLevel == LogExporter.LogLevel.SILENT
        if (enable) {
            settings.exporterLogLevel = LogExporter.LogLevel.INFO
            AppLog.init(settings, applicationContext)
        } else {
            settings.exporterLogLevel = LogExporter.LogLevel.SILENT
            settings.exporterCaptureEnabled = false
            if (settings.logSource == Settings.LogSource.APPLOG_FILE) {
                AppLog.init(settings, applicationContext)
            } else if (LogExporter.isCapturing) {
                LogExporter.stopCapture()
            }
            AppLog.init(settings, applicationContext)
        }
        render(force = true)
        Toast.makeText(this, getString(if (enable) R.string.log_viewer_logging_on else R.string.log_viewer_logging_off), Toast.LENGTH_SHORT).show()
    }

    private fun copyLogs() {
        val text = AppLog.recentLogTail(COPY_LINES).ifEmpty { AppLog.recentLogText() }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            Toast.makeText(this, R.string.log_viewer_copy_failed, Toast.LENGTH_SHORT).show()
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("CarPlay log", text))
        Toast.makeText(this, R.string.log_viewer_copied, Toast.LENGTH_SHORT).show()
    }

    private fun saveLogs() {
        val dir = getExternalFilesDir("logs") ?: File(filesDir, "logs")
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(dir, "carplay-log-$stamp.txt")
        try {
            if (!file.parentFile.exists()) file.parentFile.mkdirs()
            FileOutputStream(file).use { out ->
                out.write(AppLog.recentLogText().toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this, getString(R.string.log_viewer_saved, file.absolutePath), Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.log_viewer_save_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        private const val REFRESH_INTERVAL_MS = 1000L
        private const val COPY_LINES = 600
    }
}
