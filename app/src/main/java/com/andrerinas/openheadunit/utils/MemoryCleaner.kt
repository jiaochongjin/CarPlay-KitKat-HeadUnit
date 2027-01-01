package com.andrerinas.openheadunit.utils

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.io.File
import java.util.Locale

/** RAM figures as the system reports them. */
data class MemoryStats(
    val totalBytes: Long,
    val availBytes: Long,
) {
    val usedBytes: Long get() = (totalBytes - availBytes).coerceAtLeast(0L)
    val usedPercent: Int get() = if (totalBytes > 0) ((usedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
}

/** What one cleanup did: cache files removed, background processes ended, RAM before/after. */
data class MemoryCleanResult(
    val before: MemoryStats,
    val after: MemoryStats,
    val cacheBytesFreed: Long,
    val backgroundCandidates: Int,
    val backgroundEnded: List<String>,
    val ownPid: Int,
    val ownPssBytes: Long,
)

/**
 * Which running processes a "clean memory" pass may ask Android to kill.
 *
 * Only background apps are candidates: the CarPlay process itself, persistent processes and the
 * Bluetooth / telephony / system UI stacks are kept, because killing them would drop the iPhone's
 * link or the projection screen.
 */
object MemoryCleanPolicy {

    private val PROTECTED_EXACT = setOf(
        "android",
        "system",
        "com.android.systemui",
        "com.android.phone",
        "com.android.settings",
        "com.android.launcher",
        "com.android.launcher2",
        "com.android.launcher3",
    )

    private val PROTECTED_PREFIXES = listOf(
        "com.android.providers.",
        "com.android.bluetooth",
        "com.android.deskclock",
    )

    private val PROTECTED_KEYWORDS = listOf("bluetooth", "bt_stack", "incall")

    fun isProtected(pkg: String, ownPackage: String): Boolean {
        if (pkg == ownPackage) return true
        if (pkg in PROTECTED_EXACT) return true
        val lower = pkg.lowercase(Locale.US)
        if (PROTECTED_PREFIXES.any { lower.startsWith(it) }) return true
        if (PROTECTED_KEYWORDS.any { lower.contains(it) }) return true
        return false
    }

    /** [importance] is RunningAppProcessInfo.importance; only non-visible processes are worth killing. */
    fun isCandidate(pkg: String, ownPackage: String, importance: Int, persistent: Boolean): Boolean {
        if (persistent) return false
        if (isProtected(pkg, ownPackage)) return false
        return importance >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE
    }
}

/**
 * 车机版魔改：内存清理。
 *
 * 做三件事：清掉本应用自己的缓存目录（cacheDir / externalCacheDir / codeCacheDir，不碰身份证书、
 * 配对、配置和日志）；请求系统结束后台应用进程（killBackgroundProcesses，受 [MemoryCleanPolicy]
 * 保护，不会杀本应用、蓝牙、电话、SystemUI 等）；最后重新读取系统可用内存用于前后对比。
 * 不依赖 root 或第三方清理软件，Android 4.4.2 可直接用。
 */
object MemoryCleaner {

    fun stats(context: Context): MemoryStats {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am != null) {
            val info = ActivityManager.MemoryInfo()
            runCatching { am.getMemoryInfo(info) }
            if (info.totalMem > 0L) {
                return MemoryStats(info.totalMem, info.availMem.coerceIn(0L, info.totalMem))
            }
        }
        // Fallback for ROMs whose MemoryInfo leaves totalMem empty: read /proc/meminfo.
        val fields = HashMap<String, Long>()
        runCatching {
            File("/proc/meminfo").readLines().forEach { line ->
                val parts = line.split(':', limit = 2)
                if (parts.size == 2) {
                    val kb = parts[1].trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull() ?: return@forEach
                    fields[parts[0].trim()] = kb * 1024L
                }
            }
        }
        val total = fields["MemTotal"] ?: 0L
        val avail = fields["MemAvailable"]
            ?: ((fields["MemFree"] ?: 0L) + (fields["Buffers"] ?: 0L) + (fields["Cached"] ?: 0L))
        return MemoryStats(total, avail.coerceIn(0L, total))
    }

    /** Bytes currently used by this app's own cache directories. */
    fun cacheBytes(context: Context): Long = cacheDirs(context).sumOf { dirSize(it) }

    fun clearOwnCaches(context: Context): Long {
        var freed = 0L
        for (dir in cacheDirs(context)) {
            if (!dir.exists()) continue
            val children = dir.listFiles() ?: continue
            for (child in children) {
                freed += dirSize(child)
                runCatching { child.deleteRecursively() }
            }
        }
        return freed
    }

    /**
     * Runs the whole pass on the calling (background) thread. [killBackground] asks Android to end
     * other apps' background processes when true; when false only this app's cache is cleared.
     */
    fun clean(context: Context, killBackground: Boolean): MemoryCleanResult {
        val app = context.applicationContext
        val before = stats(app)
        val ownPkg = app.packageName
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager

        val cacheFreed = clearOwnCaches(app)
        // Drop any garbage before measuring, so the "after" figure reflects freed heap too.
        runCatching { System.gc() }

        val runningBefore = runningPackages(app, am)
        val candidates = if (killBackground && am != null) {
            runningBefore.filter { candidate(app, it, ownPkg) }.map { it.pkg }.distinct()
        } else {
            emptyList()
        }
        for (pkg in candidates) runCatching { am?.killBackgroundProcesses(pkg) }
        if (candidates.isNotEmpty()) {
            // Give the system a moment to reap the processes before reading memory again.
            runCatching { Thread.sleep(500L) }
        }
        val runningAfter = runningPackages(app, am).map { it.pkg }.toSet()
        val ended = candidates.filter { it !in runningAfter }

        val ownPid = android.os.Process.myPid()
        val ownPss = runCatching {
            val info = am?.getProcessMemoryInfo(intArrayOf(ownPid))?.firstOrNull()
            if (info != null) info.totalPss * 1024L else 0L
        }.getOrDefault(0L)

        return MemoryCleanResult(
            before = before,
            after = stats(app),
            cacheBytesFreed = cacheFreed,
            backgroundCandidates = candidates.size,
            backgroundEnded = ended,
            ownPid = ownPid,
            ownPssBytes = ownPss,
        )
    }

    /** Short human-readable size, e.g. 812 MB. */
    fun formatBytes(context: Context, bytes: Long): String =
        android.text.format.Formatter.formatShortFileSize(context, bytes.coerceAtLeast(0L))

    private data class RunningProc(val pkg: String, val importance: Int, val persistent: Boolean)

    private fun runningPackages(app: Context, am: ActivityManager?): List<RunningProc> {
        val list = runCatching { am?.runningAppProcesses }.getOrNull() ?: return emptyList()
        val pm = app.packageManager
        return list.map { p ->
            RunningProc(p.processName, p.importance, isPersistent(pm, packageOf(p.processName)))
        }
    }

    /** ApplicationInfo.FLAG_PERSISTENT is available since API 1 (RunningAppProcessInfo.flags is API 21+). */
    private fun isPersistent(pm: android.content.pm.PackageManager, pkg: String): Boolean = runCatching {
        val info = pm.getApplicationInfo(pkg, 0)
        (info.flags and android.content.pm.ApplicationInfo.FLAG_PERSISTENT) != 0
    }.getOrDefault(false)

    private fun candidate(app: Context, proc: RunningProc, ownPkg: String): Boolean {
        val pkg = packageOf(proc.pkg)
        return MemoryCleanPolicy.isCandidate(pkg, ownPkg, proc.importance, proc.persistent)
    }

    /** Maps ":remote" process names back to their package, as PackageManager knows it. */
    private fun packageOf(processName: String): String = processName.substringBefore(':')

    private fun cacheDirs(context: Context): List<File> {
        val dirs = ArrayList<File>(3)
        runCatching { context.cacheDir }.getOrNull()?.let { dirs.add(it) }
        runCatching { context.externalCacheDir }.getOrNull()?.let { dirs.add(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            runCatching { context.codeCacheDir }.getOrNull()?.let { dirs.add(it) }
        }
        return dirs.filterNotNull().distinct()
    }

    private fun dirSize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { dirSize(it) } ?: 0L
    }
}
