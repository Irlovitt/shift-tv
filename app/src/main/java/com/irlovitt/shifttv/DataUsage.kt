package com.irlovitt.shifttv

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

/** Network data one app (or one shared system identity) used in a period. */
data class AppUsage(
    val uid: Int,
    val label: String,
    val packageName: String?,
    val icon: ImageBitmap?,
    val rxBytes: Long,
    val txBytes: Long,
    val wifiBytes: Long,
    val wiredBytes: Long,
    val backgroundBytes: Long,
) {
    val totalBytes: Long get() = rxBytes + txBytes
    val backgroundPercent: Int get() = if (totalBytes == 0L) 0 else (backgroundBytes * 100 / totalBytes).toInt()
}

enum class UsagePeriod(val label: String, val millis: Long) {
    Hour("Last hour", 3_600_000L),
    Day("Today", 86_400_000L),
    Week("This week", 7 * 86_400_000L),
    Month("This month", 30 * 86_400_000L),
}

/** Reads Android's per-app network accounting. Needs usage access; call off the main thread. */
object DataUsage {

    @Suppress("DEPRECATION")
    fun query(context: Context, period: UsagePeriod): List<AppUsage> {
        val nsm = context.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
        val end = System.currentTimeMillis()
        val start = if (period == UsagePeriod.Day) startOfToday() else end - period.millis

        class Totals { var rx = 0L; var tx = 0L; var wifi = 0L; var wired = 0L; var bg = 0L }
        val byUid = HashMap<Int, Totals>()

        for ((networkType, wired) in listOf(ConnectivityManager.TYPE_WIFI to false, ConnectivityManager.TYPE_ETHERNET to true)) {
            val stats = runCatching { nsm.querySummary(networkType, null, start, end) }.getOrNull() ?: continue
            val bucket = NetworkStats.Bucket()
            while (stats.hasNextBucket()) {
                stats.getNextBucket(bucket)
                val t = byUid.getOrPut(bucket.uid) { Totals() }
                val bytes = bucket.rxBytes + bucket.txBytes
                t.rx += bucket.rxBytes
                t.tx += bucket.txBytes
                if (wired) t.wired += bytes else t.wifi += bytes
                if (bucket.state != NetworkStats.Bucket.STATE_FOREGROUND) t.bg += bytes
            }
            stats.close()
        }

        val pm = context.packageManager
        return byUid.filter { it.value.rx + it.value.tx > 0 }.map { (uid, t) ->
            val packages = runCatching { pm.getPackagesForUid(uid) }.getOrNull().orEmpty()
            val single = packages.singleOrNull()
            val label = when {
                uid == NetworkStats.Bucket.UID_REMOVED -> "Removed apps"
                uid == NetworkStats.Bucket.UID_TETHERING -> "Tethering"
                uid == 1000 || (packages.size > 1 && packages.any { it.startsWith("com.amazon") }) -> "Fire OS system"
                uid < 10_000 && single == null -> "Android system"
                single != null -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(single, 0)).toString() }.getOrDefault(single)
                packages.isNotEmpty() -> packages.joinToString()
                else -> "Unknown (uid $uid)"
            }
            val icon = single?.let { pkg ->
                runCatching { pm.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull()
            }
            AppUsage(uid, label, single, icon, t.rx, t.tx, t.wifi, t.wired, t.bg)
        }.sortedByDescending { it.totalBytes }
    }

    private fun startOfToday(): Long {
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(java.util.Locale.US, "%.2f GB", bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1L shl 20).toDouble())
    bytes >= 1L shl 10 -> String.format(java.util.Locale.US, "%.0f KB", bytes / (1L shl 10).toDouble())
    else -> "$bytes B"
}
