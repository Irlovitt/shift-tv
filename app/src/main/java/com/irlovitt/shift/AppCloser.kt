package com.irlovitt.shift

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process

/** An app that can be closed, with when it was last used if Shift may read usage history. */
data class ClosableApp(val app: TvApp, val lastUsedMs: Long?)

/**
 * Closes apps running in the background to free memory.
 *
 * Android doesn't let ordinary apps force-stop others. Shift asks Android to end the app's
 * background processes, which frees most memory; an app with a background service may restart it.
 */
object AppCloser {

    /** Usage access is granted once over ADB: `adb shell appops set com.irlovitt.shift GET_USAGE_STATS allow`. */
    fun hasUsageAccess(context: Context): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * Apps used in the last [hours], most recent first, when usage access is granted;
     * otherwise every installed app. Call off the main thread.
     */
    fun list(context: Context, hours: Int = 12): List<ClosableApp> {
        val apps = InstalledApps.load(context)
        if (!hasUsageAccess(context)) return apps.map { ClosableApp(it, null) }
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        val lastUsed = runCatching {
            usm.queryUsageStats(UsageStatsManager.INTERVAL_BEST, now - hours * 3_600_000L, now)
        }.getOrDefault(emptyList())
            .filter { it.lastTimeUsed > 0 && it.totalTimeInForeground > 0 }
            .groupBy { it.packageName }
            .mapValues { (_, stats) -> stats.maxOf { it.lastTimeUsed } }
        return apps.filter { it.packageName in lastUsed }
            .map { ClosableApp(it, lastUsed[it.packageName]) }
            .sortedByDescending { it.lastUsedMs }
    }

    /** Closes the given apps and returns roughly how many MB of memory came back. */
    fun close(context: Context, packages: Collection<String>): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val before = availableMb(am)
        packages.forEach { pkg -> runCatching { am.killBackgroundProcesses(pkg) } }
        Thread.sleep(800)
        return (availableMb(am) - before).coerceAtLeast(0)
    }

    private fun availableMb(am: ActivityManager): Long {
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return info.availMem / (1024L * 1024L)
    }
}
