package com.andrerinas.openheadunit.utils

import android.content.Context
import android.os.Environment
import java.io.File
import java.util.ArrayDeque
import java.util.Locale

/** What kind of junk a scanned entry belongs to. [defaultSelected] decides the initial checkbox. */
enum class JunkCategory(val id: String, val defaultSelected: Boolean) {
    TEMP("temp", true),
    APK("apk", true),
    EMPTY_DIR("empty_dir", true),
    THUMBNAILS("thumbnails", false),
    APP_CACHE("app_cache", false),
}

/** One scanned file or directory. [selected] is flipped by the UI checkboxes. */
data class JunkItem(
    val path: String,
    val sizeBytes: Long,
    val category: JunkCategory,
    val isDirectory: Boolean,
    var selected: Boolean = category.defaultSelected,
)

data class JunkGroup(val category: JunkCategory, val items: List<JunkItem>) {
    val totalBytes: Long get() = items.sumOf { it.sizeBytes }
}

data class JunkScanResult(val groups: List<JunkGroup>, val truncated: Boolean) {
    val items: List<JunkItem> get() = groups.flatMap { it.items }
    val totalBytes: Long get() = items.sumOf { it.sizeBytes }
}

data class JunkDeleteResult(val deletedCount: Int, val freedBytes: Long, val failedPaths: List<String>)

/** Pure name/file rules, kept free of Android types so they can be unit tested on the JVM. */
object JunkRules {

    private val TEMP_EXTENSIONS = listOf(
        ".tmp", ".temp", ".log", ".bak", ".dmp", ".crash", ".chk", ".cache",
    )

    /** Category for a regular file name, or null when the file is not junk. */
    fun categoryForFile(name: String): JunkCategory? {
        val lower = name.lowercase(Locale.US)
        if (lower.endsWith(".apk")) return JunkCategory.APK
        if (TEMP_EXTENSIONS.any { lower.endsWith(it) }) return JunkCategory.TEMP
        return null
    }

    /** Thumbnail caches (e.g. `.thumbnails` written by gallery/file managers). */
    fun isThumbnailDir(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return lower == ".thumbnails" || lower == "thumbnails_cache" || lower == ".thumbnail_cache"
    }

    /** Directories that are never scanned for ordinary junk. */
    fun isSkippedDirPath(relativePath: String): Boolean {
        val lower = relativePath.lowercase(Locale.US)
        return lower == "android/obb" || lower.startsWith("android/obb/") ||
            lower == ".android_secure" || lower == "lost.dir"
    }
}

/**
 * 车机版魔改：垃圾文件扫描与清理（无需 root）。
 *
 * 只扫描公共存储（/sdcard）上当前应用有权限看到的内容：临时/日志文件、APK 残留、空文件夹、
 * 缩略图缓存，以及 `Android/data/<其他应用>/cache` 外部缓存目录。不扫描本应用自己的目录，
 * 也不进入 `Android/obb`、`Android/data` 的其余内容；不会跟随符号链接。
 */
object JunkCleaner {

    private const val MAX_DEPTH = 12
    private const val MAX_ENTRIES_VISITED = 30000
    private const val MAX_ITEMS = 400
    private const val MAX_ITEMS_PER_CATEGORY = 150

    fun scan(context: Context): JunkScanResult {
        val root = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
            ?: return JunkScanResult(emptyList(), false)
        if (!root.exists() || !root.canRead()) return JunkScanResult(emptyList(), false)
        val ownPkg = context.packageName

        val buckets = LinkedHashMap<JunkCategory, MutableList<JunkItem>>()
        fun add(item: JunkItem): Boolean {
            val list = buckets.getOrPut(item.category) { ArrayList() }
            if (list.size >= MAX_ITEMS_PER_CATEGORY) return false
            list.add(item)
            return true
        }

        var truncated = false
        var visited = 0
        var total = 0

        // Depth-first walk with explicit stack: (directory, depth).
        val stack = ArrayDeque<Pair<File, Int>>()
        stack.addLast(root to 0)
        while (stack.isNotEmpty()) {
            val (dir, depth) = stack.removeLast()
            if (depth > MAX_DEPTH) {
                truncated = true
                continue
            }
            val children = try {
                dir.listFiles()
            } catch (e: Exception) {
                null
            } ?: continue
            for (child in children) {
                if (++visited > MAX_ENTRIES_VISITED) {
                    truncated = true
                    break
                }
                val name = child.name ?: continue
                if (isSymlink(child)) continue
                if (child.isDirectory) {
                    val rel = relativeTo(root, child)
                    // Android/data holds other apps' data: only collect their external cache dirs.
                    if (rel == "Android/data") {
                        collectAppCaches(child, ownPkg) { item ->
                            if (total >= MAX_ITEMS || !add(item)) truncated = true else total++
                        }
                        continue
                    }
                    // Never walk into obb, secure storage or lost+found.
                    if (JunkRules.isSkippedDirPath(rel)) continue
                    if (JunkRules.isThumbnailDir(name)) {
                        val size = dirSize(child)
                        if (size > 0L) {
                            if (total >= MAX_ITEMS || !add(JunkItem(child.absolutePath, size, JunkCategory.THUMBNAILS, true, false))) truncated = true else total++
                        }
                        continue
                    }
                    if (child.listFiles().isNullOrEmpty()) {
                        // Empty directory: never the storage root, never hidden/system dirs.
                        if (!name.startsWith(".")) {
                            if (total >= MAX_ITEMS || !add(JunkItem(child.absolutePath, 0L, JunkCategory.EMPTY_DIR, true, true))) truncated = true else total++
                        }
                        continue
                    }
                    stack.addLast(child to depth + 1)
                } else if (child.isFile) {
                    val category = JunkRules.categoryForFile(name) ?: continue
                    val size = child.length()
                    if (total >= MAX_ITEMS || !add(JunkItem(child.absolutePath, size, category, false))) truncated = true else total++
                }
            }
            if (visited > MAX_ENTRIES_VISITED) break
        }

        val groups = JunkCategory.values().mapNotNull { category ->
            buckets[category]?.takeIf { it.isNotEmpty() }?.let { JunkGroup(category, it) }
        }
        return JunkScanResult(groups, truncated)
    }

    /** Deletes the given items; returns how many were removed and how many bytes they occupied. */
    fun delete(items: List<JunkItem>): JunkDeleteResult {
        var count = 0
        var freed = 0L
        val failed = ArrayList<String>()
        for (item in items) {
            val file = File(item.path)
            if (!file.exists()) continue
            // Re-measure right before deleting, the scan result may be stale.
            val size = if (file.isDirectory) dirSize(file) else file.length()
            val ok = try {
                if (file.isDirectory) file.deleteRecursively() else file.delete()
            } catch (e: Exception) {
                false
            }
            if (ok && !file.exists()) {
                count++
                freed += size
            } else {
                failed.add(item.path)
            }
        }
        return JunkDeleteResult(count, freed, failed)
    }

    private fun collectAppCaches(
        androidDataDir: File,
        ownPkg: String,
        onItem: (JunkItem) -> Unit,
    ) {
        val apps = try {
            androidDataDir.listFiles()
        } catch (e: Exception) {
            null
        } ?: return
        for (appDir in apps) {
            if (!appDir.isDirectory || isSymlink(appDir)) continue
            val pkg = appDir.name ?: continue
            if (pkg == ownPkg) continue
            val cache = File(appDir, "cache")
            if (!cache.isDirectory || isSymlink(cache)) continue
            val size = dirSize(cache)
            if (size <= 0L) continue
            onItem(JunkItem(cache.absolutePath, size, JunkCategory.APP_CACHE, true, JunkCategory.APP_CACHE.defaultSelected))
        }
    }

    /** Short human-readable size, e.g. 12.4 MB. */
    fun formatBytes(context: Context, bytes: Long): String =
        android.text.format.Formatter.formatShortFileSize(context, bytes.coerceAtLeast(0L))

    private fun relativeTo(root: File, file: File): String {
        val rootPath = root.absolutePath.trimEnd('/')
        val path = file.absolutePath
        return if (path.startsWith(rootPath)) path.substring(rootPath.length).trimStart('/') else path
    }

    private fun isSymlink(file: File): Boolean = runCatching {
        val canonical = file.canonicalPath
        val absolute = file.absolutePath
        canonical != absolute
    }.getOrDefault(true)

    private fun dirSize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        val children = try {
            file.listFiles()
        } catch (e: Exception) {
            null
        } ?: return 0L
        var sum = 0L
        for (child in children) {
            if (isSymlink(child)) continue
            sum += if (child.isDirectory) dirSize(child) else child.length()
        }
        return sum
    }
}
