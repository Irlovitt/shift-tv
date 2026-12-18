package com.irlovitt.shifttv

import android.app.ActivityManager
import android.content.Context
import android.net.TrafficStats
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import java.io.File

/** A snapshot of what an app is allowed to read about the TV's hardware. */
data class SystemSnapshot(
    val memUsedMb: Long,
    val memTotalMb: Long,
    val lowMemory: Boolean,
    val storageFreeGb: Double,
    val storageTotalGb: Double,
    /** Current speed of each CPU core in MHz; 0 means the core is asleep or unreadable. */
    val coreMhz: List<Int>,
    val coreMaxMhz: Int,
    val tempC: Double?,
    val downKbps: Long,
    val upKbps: Long,
    val uptimeMinutes: Long,
) {
    val memPercent: Int get() = if (memTotalMb == 0L) 0 else (memUsedMb * 100 / memTotalMb).toInt()

    /** Average core speed as a share of the fastest core speed, a rough stand-in for CPU load. */
    val cpuSpeedPercent: Int?
        get() = if (coreMaxMhz <= 0 || coreMhz.isEmpty()) null else (coreMhz.average() * 100 / coreMaxMhz).toInt()
}

/** Reads system stats; keep one instance so network speed can be measured between reads. */
class SystemStats(private val context: Context) {
    private var lastRx = TrafficStats.getTotalRxBytes()
    private var lastTx = TrafficStats.getTotalTxBytes()
    private var lastTime = SystemClock.elapsedRealtime()
    private val coreMax: Int by lazy { cores().maxOfOrNull { readInt(File(it, "cpufreq/cpuinfo_max_freq")) ?: 0 }?.div(1000) ?: 0 }

    fun read(): SystemSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val total = mem.totalMem / MB
        val used = (mem.totalMem - mem.availMem) / MB

        val stat = StatFs(Environment.getDataDirectory().path)
        val freeGb = stat.availableBytes / GB
        val totalGb = stat.totalBytes / GB

        val now = SystemClock.elapsedRealtime()
        val rx = TrafficStats.getTotalRxBytes()
        val tx = TrafficStats.getTotalTxBytes()
        val seconds = ((now - lastTime) / 1000.0).coerceAtLeast(0.5)
        val down = if (rx >= 0 && lastRx >= 0) ((rx - lastRx) * 8 / 1000 / seconds).toLong() else 0L
        val up = if (tx >= 0 && lastTx >= 0) ((tx - lastTx) * 8 / 1000 / seconds).toLong() else 0L
        lastRx = rx; lastTx = tx; lastTime = now

        return SystemSnapshot(
            memUsedMb = used,
            memTotalMb = total,
            lowMemory = mem.lowMemory,
            storageFreeGb = freeGb,
            storageTotalGb = totalGb,
            coreMhz = cores().map { (readInt(File(it, "cpufreq/scaling_cur_freq")) ?: 0) / 1000 },
            coreMaxMhz = coreMax,
            tempC = readTemperature(),
            downKbps = down.coerceAtLeast(0),
            upKbps = up.coerceAtLeast(0),
            uptimeMinutes = SystemClock.elapsedRealtime() / 60_000,
        )
    }

    private fun cores(): List<File> =
        File("/sys/devices/system/cpu").listFiles { f -> f.name.matches(Regex("cpu\\d+")) }
            ?.sortedBy { it.name.removePrefix("cpu").toInt() } ?: emptyList()

    /** The hottest readable thermal zone, if any. Values are usually in thousandths of a degree. */
    private fun readTemperature(): Double? {
        val zones = File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") } ?: return null
        return zones.mapNotNull { readInt(File(it, "temp")) }
            .map { if (it > 1000) it / 1000.0 else it.toDouble() }
            .filter { it in 10.0..130.0 }
            .maxOrNull()
    }

    private fun readInt(file: File): Int? = runCatching { file.readText().trim().toInt() }.getOrNull()

    companion object {
        private const val MB = 1024L * 1024L
        private const val GB = 1024.0 * 1024.0 * 1024.0
    }
}
