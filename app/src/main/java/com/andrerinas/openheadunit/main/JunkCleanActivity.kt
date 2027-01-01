package com.andrerinas.openheadunit.main

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Environment
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.app.BaseActivity
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.JunkCategory
import com.andrerinas.openheadunit.utils.JunkCleaner
import com.andrerinas.openheadunit.utils.JunkDeleteResult
import com.andrerinas.openheadunit.utils.JunkGroup
import com.andrerinas.openheadunit.utils.JunkItem
import com.andrerinas.openheadunit.utils.JunkScanResult

/**
 * 车机版魔改：垃圾清理界面。
 *
 * 打开即扫描公共存储（/sdcard），按类别列出可清理的垃圾文件：临时/日志文件、安装包残留（APK）、
 * 空文件夹默认勾选；缩略图缓存、其他应用的外部缓存目录默认不勾选，可手动勾选。删除前二次确认，
 * 删除后显示实际删除项数与释放空间并重新扫描；扫描与删除都在后台线程执行。
 */
class JunkCleanActivity : BaseActivity() {

    private lateinit var summaryView: TextView
    private lateinit var rescanButton: Button
    private lateinit var listContainer: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var deleteButton: Button
    private val handler = Handler(Looper.getMainLooper())

    private var result: JunkScanResult? = null
    private var busy = false
    private val groupViews = ArrayList<GroupViews>()
    private var syncing = false

    private class GroupViews(val group: JunkGroup, val header: CheckBox) {
        val rows = ArrayList<Pair<JunkItem, CheckBox>>()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_junk_clean)
        summaryView = findViewById(R.id.junk_summary)
        rescanButton = findViewById(R.id.junk_rescan)
        listContainer = findViewById(R.id.junk_list)
        statusView = findViewById(R.id.junk_status)
        deleteButton = findViewById(R.id.junk_delete_btn)
        findViewById<Button>(R.id.junk_close).setOnClickListener { finish() }
        rescanButton.setOnClickListener { startScan() }
        deleteButton.setOnClickListener { confirmDelete() }
        startScan()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
    }

    private fun startScan() {
        if (busy) return
        busy = true
        rescanButton.isEnabled = false
        deleteButton.isEnabled = false
        summaryView.text = getString(R.string.junk_scanning)
        listContainer.removeAllViews()
        groupViews.clear()
        val app = applicationContext
        Thread({
            val scanned = try {
                JunkCleaner.scan(app)
            } catch (e: Exception) {
                AppLog.w("JunkClean: scan failed (${e.javaClass.simpleName}: ${e.message})")
                null
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                busy = false
                rescanButton.isEnabled = true
                if (scanned == null) {
                    summaryView.text = getString(R.string.junk_scan_failed)
                } else {
                    result = scanned
                    renderGroups(scanned)
                }
            }
        }, "junk-scan").start()
    }

    private fun renderGroups(scanned: JunkScanResult) {
        listContainer.removeAllViews()
        groupViews.clear()
        val items = scanned.items
        if (items.isEmpty()) {
            summaryView.text = getString(R.string.junk_empty)
            updateSelectionSummary()
            return
        }
        summaryView.text = getString(
            R.string.junk_summary,
            JunkCleaner.formatBytes(this, scanned.totalBytes),
            items.size,
        )
        for (group in scanned.groups) {
            addGroup(group)
        }
        if (scanned.truncated) {
            val note = TextView(this)
            note.text = getString(R.string.junk_truncated_note)
            note.setTextColor(0xFF9AA5B1.toInt())
            note.textSize = 12f
            note.setPadding(0, 4, 0, 4)
            listContainer.addView(note)
        }
        updateSelectionSummary()
    }

    private fun addGroup(group: JunkGroup) {
        val header = CheckBox(this)
        header.text = getString(
            R.string.junk_group_title,
            getString(categoryTitle(group.category)),
            group.items.size,
            JunkCleaner.formatBytes(this, group.totalBytes),
        )
        header.setTextColor(Color.WHITE)
        header.textSize = 14f
        header.isChecked = group.items.all { it.selected }
        listContainer.addView(header)
        val views = GroupViews(group, header)
        groupViews.add(views)

        header.setOnCheckedChangeListener { _, checked ->
            if (syncing) return@setOnCheckedChangeListener
            syncing = true
            group.items.forEach { it.selected = checked }
            views.rows.forEach { (_, box) -> box.isChecked = checked }
            syncing = false
            updateSelectionSummary()
        }

        val shown = group.items.take(MAX_ROWS_PER_GROUP)
        for (item in shown) {
            val box = CheckBox(this)
            box.text = getString(R.string.junk_item_text, displayPath(item.path), JunkCleaner.formatBytes(this, item.sizeBytes))
            box.setTextColor(0xFFD8DEE9.toInt())
            box.textSize = 12f
            box.isChecked = item.selected
            box.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            box.setPadding(24, 0, 0, 0)
            box.setOnCheckedChangeListener { _, checked ->
                if (syncing) return@setOnCheckedChangeListener
                item.selected = checked
                syncing = true
                header.isChecked = group.items.all { it.selected }
                syncing = false
                updateSelectionSummary()
            }
            listContainer.addView(box)
            views.rows.add(item to box)
        }
        if (group.items.size > shown.size) {
            val note = TextView(this)
            note.text = getString(R.string.junk_group_cap_note, shown.size, group.items.size - shown.size, group.items.size)
            note.setTextColor(0xFF9AA5B1.toInt())
            note.textSize = 11f
            note.setPadding(24, 0, 0, 6)
            listContainer.addView(note)
        }
    }

    private fun categoryTitle(category: JunkCategory): Int = when (category) {
        JunkCategory.TEMP -> R.string.junk_group_temp
        JunkCategory.APK -> R.string.junk_group_apk
        JunkCategory.EMPTY_DIR -> R.string.junk_group_empty_dir
        JunkCategory.THUMBNAILS -> R.string.junk_group_thumbnails
        JunkCategory.APP_CACHE -> R.string.junk_group_app_cache
    }

    private fun updateSelectionSummary() {
        val selected = result?.items?.filter { it.selected } ?: emptyList()
        if (selected.isEmpty()) {
            deleteButton.text = getString(R.string.junk_delete_none)
            deleteButton.isEnabled = false
        } else {
            deleteButton.text = getString(
                R.string.junk_delete_selected,
                selected.size,
                JunkCleaner.formatBytes(this, selected.sumOf { it.sizeBytes }),
            )
            deleteButton.isEnabled = !busy
        }
    }

    private fun confirmDelete() {
        if (busy) return
        val selected = result?.items?.filter { it.selected } ?: return
        if (selected.isEmpty()) return
        val size = JunkCleaner.formatBytes(this, selected.sumOf { it.sizeBytes })
        AlertDialog.Builder(this)
            .setTitle(R.string.junk_confirm_title)
            .setMessage(getString(R.string.junk_confirm_message, selected.size, size))
            .setPositiveButton(R.string.junk_confirm_ok) { _, _ -> doDelete(selected) }
            .setNegativeButton(R.string.junk_confirm_cancel, null)
            .show()
    }

    private fun doDelete(selected: List<JunkItem>) {
        busy = true
        rescanButton.isEnabled = false
        deleteButton.isEnabled = false
        statusView.text = getString(R.string.junk_deleting)
        Thread({
            val deleted = try {
                JunkCleaner.delete(selected)
            } catch (e: Exception) {
                AppLog.w("JunkClean: delete failed (${e.javaClass.simpleName}: ${e.message})")
                null
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                busy = false
                if (deleted == null) {
                    statusView.text = getString(R.string.junk_delete_failed)
                } else {
                    onDeleted(deleted)
                }
                startScan()
            }
        }, "junk-delete").start()
    }

    private fun onDeleted(deleted: JunkDeleteResult) {
        val freed = JunkCleaner.formatBytes(this, deleted.freedBytes)
        val text = when {
            deleted.failedPaths.isEmpty() -> getString(R.string.junk_deleted, deleted.deletedCount, freed)
            else -> getString(R.string.junk_deleted_partial, deleted.deletedCount, freed, deleted.failedPaths.size)
        }
        statusView.text = text
        AppLog.i(
            "JunkClean: deleted=${deleted.deletedCount} freed=$freed " +
                "failed=${deleted.failedPaths.size}${if (deleted.failedPaths.isNotEmpty()) " (" + deleted.failedPaths.take(5).joinToString(",") + ")" else ""}"
        )
    }

    /** Shows paths relative to the storage root to keep rows readable. */
    private fun displayPath(path: String): String {
        val root = runCatching { Environment.getExternalStorageDirectory()?.absolutePath }.getOrNull() ?: return path
        val prefix = root.trimEnd('/') + "/"
        return if (path.startsWith(prefix)) path.substring(prefix.length) else path
    }

    companion object {
        private const val MAX_ROWS_PER_GROUP = 120
    }
}
