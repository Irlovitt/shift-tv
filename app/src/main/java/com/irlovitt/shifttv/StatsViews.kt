@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

/** Live system stats, refreshed every [intervalMs] while on screen. */
@Composable
fun rememberSystemSnapshot(intervalMs: Long = 2_000): State<SystemSnapshot?> {
    val context = LocalContext.current
    val stats = remember { SystemStats(context.applicationContext) }
    return produceState<SystemSnapshot?>(initialValue = null) {
        while (true) {
            value = withContext(Dispatchers.IO) { runCatching { stats.read() }.getOrNull() }
            delay(intervalMs)
        }
    }
}

/** The System section of the quick panel. */
@Composable
fun SystemStatsSection(snapshot: SystemSnapshot?) {
    if (snapshot == null) {
        Text("Reading…", color = QuietText)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StatLine("Memory", "${snapshot.memUsedMb} of ${snapshot.memTotalMb} MB used (${snapshot.memPercent}%)" + if (snapshot.lowMemory) " · low" else "")
        Meter(snapshot.memPercent, warn = snapshot.memPercent >= 85)
        val cpu = snapshot.cpuSpeedPercent
        if (cpu != null) {
            StatLine("CPU clock speed (not usage)", "$cpu% of max (${snapshot.coreMaxMhz} MHz)")
            Meter(cpu, warn = cpu >= 90)
            StatLine("Cores", snapshot.coreMhz.joinToString("  ") { if (it == 0) "idle" else "$it" } + " MHz")
        } else {
            StatLine("CPU", "Not readable on this TV")
        }
        snapshot.tempC?.let { StatLine("Chip temperature", String.format(Locale.US, "%.0f °C", it)) }
        StatLine("Network", "↓ ${formatKbps(snapshot.downKbps)}   ↑ ${formatKbps(snapshot.upKbps)}")
        StatLine("Storage", String.format(Locale.US, "%.1f GB free of %.1f GB", snapshot.storageFreeGb, snapshot.storageTotalGb))
        StatLine("Up time", formatUptime(snapshot.uptimeMinutes))
    }
}

/** A small corner readout shown on Shift's screens when turned on. */
@Composable
fun StatsOverlay(snapshot: SystemSnapshot?, modifier: Modifier = Modifier) {
    if (snapshot == null) return
    Column(
        modifier = modifier
            .background(Color(0xCC000000), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        val cpu = snapshot.cpuSpeedPercent
        OverlayLine("RAM ${snapshot.memPercent}%  ${snapshot.memUsedMb}/${snapshot.memTotalMb} MB")
        OverlayLine(if (cpu != null) "CPU clock $cpu%" else "CPU n/a")
        snapshot.tempC?.let { OverlayLine(String.format(Locale.US, "%.0f °C", it)) }
        OverlayLine("↓ ${formatKbps(snapshot.downKbps)}  ↑ ${formatKbps(snapshot.upKbps)}")
    }
}

@Composable
private fun StatLine(label: String, value: String) {
    Column {
        Text(label, color = QuietText, style = MaterialTheme.typography.labelMedium)
        Text(value, color = Color.White, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun OverlayLine(text: String) {
    Text(text, color = Color.White, style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun Meter(percent: Int, warn: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(Color(0xFF2A333D)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(percent.coerceIn(0, 100) / 100f)
                .height(6.dp)
                .background(if (warn) Color(0xFFE5674B) else Color(0xFF4F8CFF)),
        )
    }
}

private fun formatKbps(kbps: Long): String =
    if (kbps >= 1000) String.format(Locale.US, "%.1f Mbps", kbps / 1000.0) else "$kbps kbps"

private fun formatUptime(minutes: Long): String {
    val days = minutes / 1440
    val hours = (minutes % 1440) / 60
    val mins = minutes % 60
    return when {
        days > 0 -> "${days}d ${hours}h"
        hours > 0 -> "${hours}h ${mins}m"
        else -> "${mins}m"
    }
}
