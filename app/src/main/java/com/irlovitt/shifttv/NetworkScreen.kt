@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/** Full-screen Network page: connection, speed test, per-app data use and the firewall. */
@Composable
fun NetworkScreen(state: ShiftState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    BackHandler { state.networkOpen = false; state.advancedOpen = true }

    val info by produceState<NetInfo?>(initialValue = null) {
        while (true) {
            value = withContext(Dispatchers.IO) { runCatching { NetInfoReader.read(context) }.getOrNull() }
            delay(3_000)
        }
    }

    var speedRunning by remember { mutableStateOf(false) }
    var speedProgress by remember { mutableStateOf<String?>(null) }
    var speed by remember { mutableStateOf<SpeedResult?>(null) }

    val usageAccess = remember { AppCloser.hasUsageAccess(context) }
    var period by remember { mutableStateOf(UsagePeriod.Day) }
    var reloadKey by remember { mutableIntStateOf(0) }
    val usage by produceState<List<AppUsage>?>(initialValue = null, period, reloadKey) {
        value = null
        value = if (usageAccess) withContext(Dispatchers.IO) { runCatching { DataUsage.query(context, period) }.getOrDefault(emptyList()) } else emptyList()
    }
    var detail by remember { mutableStateOf<AppUsage?>(null) }
    // The firewall's own app list, so blocking works without usage access.
    var choosing by remember { mutableStateOf(false) }

    // Blocking needs Android's one-time VPN consent; remember which app was waiting for it.
    var pendingBlock by remember { mutableStateOf<String?>(null) }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val pkg = pendingBlock
        pendingBlock = null
        if (result.resultCode == Activity.RESULT_OK && pkg != null) {
            state.setBlocked(pkg, true)
            FirewallVpnService.apply(context)
        }
    }
    fun setBlocked(pkg: String, block: Boolean) {
        if (block) {
            val prepare = VpnService.prepare(context)
            if (prepare != null) {
                pendingBlock = pkg
                consent.launch(prepare)
                return
            }
        }
        state.setBlocked(pkg, block)
        FirewallVpnService.apply(context)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .trapFocus()
            .background(Color(0xF7101418))
            .padding(horizontal = 64.dp, vertical = 32.dp),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        ) {
            Text("Network", style = MaterialTheme.typography.displaySmall, color = Color.White)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DialogButton(if (speedRunning) "Testing…" else "Run speed test", Modifier.width(220.dp).focusRequesterIf(first, true)) {
                    if (speedRunning) return@DialogButton
                    speedRunning = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            SpeedTest.run { msg -> scope.launch { speedProgress = msg } }
                        }
                        speed = result
                        speedProgress = null
                        speedRunning = false
                    }
                }
                DialogButton("Fire TV network settings", Modifier.width(280.dp)) {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure {
                        runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                }
                DialogButton("Back", Modifier.width(140.dp)) { state.networkOpen = false; state.advancedOpen = true }
            }

            Card("Connection") { ConnectionDetails(info) }

            Card("Speed test") {
                val s = speed
                when {
                    speedProgress != null -> Text(speedProgress ?: "", color = QuietText)
                    s == null -> Text("Not run yet. Uses about 50 MB of data.", color = QuietText)
                    else -> {
                        Line("Download", String.format(Locale.US, "%.1f Mbps", s.downloadMbps))
                        Line("Latency", "${s.latencyMs} ms · jitter ${s.jitterMs} ms")
                        Line("Streaming", s.streamingVerdict)
                    }
                }
            }

            Card("Firewall") {
                val blocked = state.blockedApps
                Text(
                    if (blocked.isEmpty()) "Off. Choose apps to block their internet access."
                    else "Blocking internet for ${blocked.size} app${if (blocked.size == 1) "" else "s"}. Uses Android's VPN feature on the TV only; nothing is sent anywhere. Comes back on by itself when the TV restarts.",
                    color = QuietText,
                )
                DialogButton("Choose apps to block", Modifier.width(280.dp)) { choosing = true }
            }

            Text("App network use", style = MaterialTheme.typography.titleLarge, color = Color.White)
            if (!usageAccess) {
                Text(
                    "Grant usage access once over ADB to see each app's data:\nadb shell appops set com.irlovitt.shifttv GET_USAGE_STATS allow",
                    color = QuietText,
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    UsagePeriod.entries.forEach { p ->
                        DialogButton(if (p == period) "• ${p.label}" else p.label, Modifier.width(170.dp)) {
                            period = p
                            reloadKey++
                        }
                    }
                }
                val list = usage
                when {
                    list == null -> Text("Loading…", color = QuietText)
                    list.isEmpty() -> Text("No network use recorded for this period.", color = QuietText)
                    else -> {
                        val max = list.first().totalBytes.coerceAtLeast(1)
                        list.forEach { item ->
                            UsageRow(item, max, blocked = item.packageName in state.blockedApps) { detail = item }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    if (choosing) {
        // Apps, or (Left) background services with no icon; Right goes back to apps.
        var showServices by remember { mutableStateOf(false) }
        var note by remember { mutableStateOf<String?>(null) }
        val firstItem = remember { FocusRequester() }
        val apps by produceState<List<TvApp>?>(initialValue = null) {
            value = withContext(Dispatchers.IO) { runCatching { InstalledApps.load(context) }.getOrDefault(emptyList()) }
        }
        val services by produceState<List<FirewallService>?>(initialValue = null) {
            value = withContext(Dispatchers.IO) { runCatching { FirewallServices.list(context) }.getOrDefault(emptyList()) }
        }
        // Data each one used in the chosen period (with usage access): the busiest come first.
        val used: Map<String, Long> = usage.orEmpty().mapNotNull { u -> u.packageName?.let { it to u.totalBytes } }.toMap()
        data class Entry(val pkg: String, val label: String, val essential: String?, val description: String?)
        val entries: List<Entry>? = if (showServices) {
            services?.map { Entry(it.packageName, it.label, it.essential, it.description) }
        } else {
            apps?.map { Entry(it.packageName, it.label, FirewallServices.essential(context, it.packageName, Int.MAX_VALUE), null) }
        }?.sortedWith(compareByDescending<Entry> { used[it.pkg] ?: 0L }.thenBy { it.label.lowercase() })
        LaunchedEffect(showServices, entries?.size) { note = null; runCatching { firstItem.requestFocus() } }
        ShiftDialog(title = "Block internet", onDismiss = { choosing = false }, width = 620.dp) { focus ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FirewallPill("\u25C0  Services", showServices)
                FirewallPill("Apps  \u25B6", !showServices)
            }
            Text(
                if (showServices) "Background parts of Fire OS and your apps that have no icon. Ones Fire TV needs can't be blocked. Press Right for apps."
                else "Blocked apps can't reach the internet; everything else works as usual. Press Left for background services.",
                color = QuietText,
            )
            note?.let { Text(it, color = Accent) }
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .height(340.dp)
                    .verticalScroll(rememberScrollState())
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (e.key) {
                            Key.DirectionLeft -> { showServices = true; true }
                            Key.DirectionRight -> { showServices = false; true }
                            else -> false
                        }
                    },
            ) {
                if (entries == null) Text("Loading\u2026", color = QuietText)
                entries?.forEachIndexed { i, entry ->
                    val isBlocked = entry.pkg in state.blockedApps
                    val status = when {
                        entry.essential != null -> "Needed by Fire TV"
                        isBlocked -> "Blocked"
                        else -> "Allowed"
                    }
                    val data = used[entry.pkg]?.takeIf { it > 0 }?.let { "  \u00b7  ${formatBytes(it)}" } ?: ""
                    val mod = Modifier.focusRequesterIf(focus, i == 0).then(if (i == 0) Modifier.focusRequester(firstItem) else Modifier)
                    val choose = {
                        if (entry.essential != null) {
                            note = "${entry.label} is needed for ${entry.essential}, so the firewall leaves it alone."
                        } else {
                            setBlocked(entry.pkg, !isBlocked)
                        }
                    }
                    // Services: what each does (or belongs to), and its package name to look it up.
                    if (entry.description != null) {
                        DetailButton("${entry.label}: $status$data", "${entry.description}  \u00b7  ${entry.pkg}", mod, choose)
                    } else {
                        DialogButton("${entry.label}: $status$data", mod, choose)
                    }
                }
                DialogButton("Done", Modifier.focusRequesterIf(focus, entries.isNullOrEmpty())) { choosing = false }
            }
        }
    }

    detail?.let { item ->
        val pkg = item.packageName
        val isBlocked = pkg != null && pkg in state.blockedApps
        ShiftDialog(title = item.label, onDismiss = { detail = null }) { focus ->
            Line("Total", formatBytes(item.totalBytes))
            Line("Downloaded / uploaded", "${formatBytes(item.rxBytes)} / ${formatBytes(item.txBytes)}")
            Line("Wi-Fi / wired", "${formatBytes(item.wifiBytes)} / ${formatBytes(item.wiredBytes)}")
            Line("In the background", "${formatBytes(item.backgroundBytes)} (${item.backgroundPercent}%)")
            if (pkg != null && pkg != context.packageName) {
                DialogButton(if (isBlocked) "Allow internet" else "Block internet", Modifier.focusRequesterIf(focus, true)) {
                    detail = null
                    setBlocked(pkg, !isBlocked)
                }
                DialogButton("App info") {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            } else {
                Text("System services can't be blocked individually.", color = QuietText)
            }
            DialogButton("Close", Modifier.focusRequesterIf(focus, pkg == null || pkg == context.packageName)) { detail = null }
        }
    }
}

@Composable
private fun ConnectionDetails(info: NetInfo?) {
    if (info == null) {
        Text("Reading…", color = QuietText)
        return
    }
    Line("Connected by", info.type + if (info.type != "Not connected" && !info.validated) " (no internet)" else "")
    if (info.addresses.isNotEmpty()) Line("IP address", info.addresses.joinToString("\n"))
    info.gateway?.let { Line("Router (gateway)", it) }
    if (info.dns.isNotEmpty()) Line("DNS servers", info.dns.joinToString(", "))
    val privateDns = when {
        info.privateDnsActive -> "On (${info.privateDnsHost ?: "automatic"})"
        info.privateDnsMode == "hostname" -> "Set to ${info.privateDnsHost} but not active"
        info.privateDnsMode == "off" -> "Off"
        else -> "Automatic"
    }
    Line("Private DNS", privateDns)
    if (info.type == "Wi-Fi") {
        Line("Wi-Fi network", info.ssid ?: "Hidden (grant location access over ADB to show the name)")
        val bars = info.signalBars
        Line(
            "Signal",
            (if (bars != null) "▂▄▆█".take(bars.coerceIn(0, 4)).padEnd(4, '·') + "  " else "") +
                (info.rssi?.let { "$it dBm" } ?: "unknown"),
        )
        listOfNotNull(info.band, info.wifiLinkMbps?.let { "$it Mbps link" }).takeIf { it.isNotEmpty() }?.let {
            Line("Band and link speed", it.joinToString(" · "))
        }
    }
    when (info.ethernetPlugged) {
        true -> Line("Ethernet", "Cable plugged in" + (info.ethernetMbps?.let { " · $it Mbps" } ?: ""))
        false -> Line("Ethernet", "No cable")
        null -> Unit
    }
}

@Composable
private fun UsageRow(item: AppUsage, max: Long, blocked: Boolean, onClick: () -> Unit) {
    Surface(
        border = focusRing(shape = RoundedCornerShape(10.dp)),
        glow = focusGlow(),
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(10.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.01f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .background(PanelColor)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Box(modifier = Modifier.size(40.dp)) {
                item.icon?.let { Image(bitmap = it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.size(40.dp)) }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    item.label + if (blocked) "  · blocked" else "",
                    color = if (blocked) Color(0xFFE5674B) else Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Box(modifier = Modifier.fillMaxWidth().height(5.dp).background(Color(0xFF2A333D), RoundedCornerShape(3.dp))) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth((item.totalBytes.toFloat() / max).coerceIn(0.02f, 1f))
                            .height(5.dp)
                            .background(Color(0xFF4F8CFF), RoundedCornerShape(3.dp)),
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.width(220.dp)) {
                Text(formatBytes(item.totalBytes), color = Color.White)
                Text(
                    "↓ ${formatBytes(item.rxBytes)}  ↑ ${formatBytes(item.txBytes)} · ${item.backgroundPercent}% background",
                    color = QuietText,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun Card(title: String, content: @Composable () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .background(PanelColor, RoundedCornerShape(14.dp))
            .padding(20.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
        content()
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(label, color = QuietText, modifier = Modifier.width(220.dp))
        Text(value, color = Color.White)
    }
}

/** Which list the firewall shows: Services on the left, Apps on the right (the top bar's pill style). */
@Composable
private fun FirewallPill(text: String, selected: Boolean) {
    Box(
        modifier = Modifier
            .background(if (selected) Color(0xFFE6E1E5) else Color(0x664A4458), RoundedCornerShape(50))
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(text, color = if (selected) Color(0xFF49454F) else Color(0xFFE6E1E5), style = MaterialTheme.typography.labelLarge)
    }
}
