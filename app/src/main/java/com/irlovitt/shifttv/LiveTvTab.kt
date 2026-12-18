@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, ExperimentalTvMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.irlovitt.shifttv

import androidx.compose.foundation.Image
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.basicMarquee
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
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
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** The Live TV tab: Fire TV's channels (antenna and app channels) with what's on now and next. */
@Composable
fun LiveTvTab(refreshKey: Int) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("shifttv", android.content.Context.MODE_PRIVATE) }
    var setupDone by remember { mutableStateOf(prefs.getBoolean("livetv_setup_done", false)) }
    if (!setupDone) {
        LiveTvSetup { prefs.edit().putBoolean("livetv_setup_done", true).apply(); setupDone = true }
        return
    }
    var reload by remember { mutableIntStateOf(0) }
    var settingUp by remember { mutableStateOf(false) }
    var freeOpen by remember { mutableStateOf(false) }
    var hdhrOpen by remember { mutableStateOf(false) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val topButton = remember { androidx.compose.ui.focus.FocusRequester() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var lastUp by remember { mutableStateOf(0L) }
    val data by produceState<Pair<List<TvChannel>, Map<Long, List<TvProgram>>>?>(initialValue = null, reload, refreshKey) {
        value = withContext(Dispatchers.IO) {
            val antenna = prefs.getBoolean("livetv_antenna", true)
            val fire = if (antenna) runCatching { LiveTv.channels(context) }.getOrDefault(emptyList()) else emptyList()
            val firePrograms = runCatching { LiveTv.programs(context) }.getOrDefault(emptyMap())
            val free = runCatching { FreeTv.channels(context) }.getOrDefault(emptyList())
            val freePrograms = runCatching { FreeTv.programs(context, free) }.getOrDefault(emptyMap())
            val hdhr = if (HdHomeRun.enabled(context)) runCatching { HdHomeRun.channels(context) }.getOrDefault(emptyList()) else emptyList()
            val hdhrPrograms = if (hdhr.isNotEmpty()) runCatching { HdHomeRun.programs(context) }.getOrDefault(emptyMap()) else emptyMap()
            // Playlists sometimes list the same channel twice; two rows with one id crash the guide's list.
            (fire + hdhr + free.map { it.tv }).distinctBy { it.id } to (firePrograms + hdhrPrograms + freePrograms)
        }
    }
    var filter by remember { mutableStateOf<String?>(null) }
    var listedOnly by remember { mutableStateOf(prefs.getBoolean("livetv_listed_only", false)) }
    var focusedChannel by remember { mutableStateOf<TvChannel?>(null) }
    var preview by remember { mutableStateOf<TvChannel?>(null) }
    // Start the preview once the highlight rests on a channel, not while scrolling past.
    androidx.compose.runtime.LaunchedEffect(focusedChannel) {
        kotlinx.coroutines.delay(800)
        preview = focusedChannel
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
      Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.Top) {
       Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Fire TV scans its own antenna channels; Shift TV only imports Fire TV's list.
            DialogButton("Refresh", Modifier.width(120.dp).focusRequesterIf(topButton, true)) { FreeTv.clearDead(context); reload++ }
            DialogButton("Free channels", Modifier.width(160.dp)) { freeOpen = true }
            DialogButton("HDHomeRun", Modifier.width(160.dp)) { hdhrOpen = true }
            DialogButton("Set up", Modifier.width(110.dp)) { prefs.edit().putBoolean("livetv_setup_done", false).apply(); setupDone = false }
            if (!LiveTv.canRead(context)) DialogButton("Import Fire TV channels", Modifier.width(280.dp)) { settingUp = true }
        }
        // Services in the guide: pick one to show only its channels.
        val sources = data?.first?.map { it.source }?.distinct().orEmpty()
        if (sources.size > 1) {
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(if (listedOnly) "With listings only" else "All channels", listedOnly) { listedOnly = !listedOnly; prefs.edit().putBoolean("livetv_listed_only", listedOnly).apply() } }
                item { FilterChip("All", filter == null) { filter = null } }
                items(sources) { src -> FilterChip(src, filter == src) { filter = if (filter == src) null else src } }
            }
        }
       }
       PreviewWindow(preview)
      }
        val d = data
        when {
            d == null -> Text("Reading Fire TV's channel list…", color = QuietText)
            d.first.isEmpty() -> Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().background(PanelColor, RoundedCornerShape(16.dp)).padding(24.dp),
            ) {
                Text("No channels found yet", style = MaterialTheme.typography.titleLarge, color = Color.White)
                Text(
                    (if (!LiveTv.canRead(context)) "Fire TV keeps its channel list private. Choose Import Fire TV channels so Shift TV can read it.\n" else "") +
                        "No Fire TV channels yet? Scan in Fire TV's own settings (Settings → Live TV → Channel Scan), then choose Refresh.\n" +
                        "Free channels (Pluto TV, Samsung TV Plus) need an internet connection; choose Free channels to turn sources on or add your own playlist.",
                    color = QuietText,
                )
                PaidTvRow()
            }
            else -> {
                val (allChannels, programs) = d
                // Free channels load without help, so a list without antenna channels usually means
                // Shift TV can't read Fire TV's private channel list yet: say so, with the fix.
                if (!LiveTv.canRead(context) && allChannels.none { it.source == LiveTv.FIRE_TV }) Text(
                    "Your Fire TV channels (antenna) aren't listed yet. Fire TV keeps its channel list private: choose Import Fire TV channels to bring them in.",
                    color = Accent, style = MaterialTheme.typography.bodyMedium,
                )
                val channels = (if (filter == null) allChannels else allChannels.filter { it.source == filter })
                    .filter { !listedOnly || programs[it.id].orEmpty().isNotEmpty() }
                val bySource = channels.groupBy { if (it.group != null) "${it.source}  \u00b7  ${it.group}" else it.source }
                Text(
                    "${channels.size} channels" + (filter?.let { " from $it" } ?: "") + if (programs.isEmpty()) " · no listings yet (they fill in after a scan or once the app updates its guide)" else "",
                    color = QuietText, style = MaterialTheme.typography.labelMedium,
                )
                Text("Tip: tap a direction twice quickly to move three places.", color = QuietText, style = MaterialTheme.typography.labelSmall)
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 40.dp),
                ) {
                    stickyHeader(key = "times") { TimeHeader(windowStart(System.currentTimeMillis())) }
                    bySource.forEach { (source, list) ->
                        item(key = "h_$source") {
                            Column {
                                Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp).height(1.dp).background(Color(0x33FFFFFF)))
                                Text(source, style = MaterialTheme.typography.titleMedium, color = Color.White)
                            }
                        }
                        items(list, key = { it.id }) { ch ->
                            ChannelRow(ch, programs[ch.id].orEmpty(), windowStart(System.currentTimeMillis()), onFocused = { focusedChannel = ch }) {
                                if (ch.stream != null) {
                                    StreamPlayerActivity.lineup = allChannels.filter { it.source == ch.source && it.stream != null }
                                    StreamPlayerActivity.guide = programs
                                }
                                LiveTv.watch(context, ch)
                            }
                        }
                    }
                    item(key = "paid") { PaidTvRow() }
                }
            }
        }
    }
    if (settingUp) OnePressSetupDialog { settingUp = false; reload++ }
    if (hdhrOpen) HdHomeRunDialog { hdhrOpen = false; reload++ }
    if (freeOpen) FreeChannelsDialog { freeOpen = false; reload++ }
}

/** The guide shows this window: from the last half hour mark, two hours ahead. */
private const val WINDOW_MS = 2 * 3_600_000L
private fun windowStart(now: Long) = now - now % (30 * 60_000L)

/** Widths shared by the time header and the rows so blocks line up under their times. */
private val NUMBER_W = 56.dp
private val LOGO_W = 64.dp
private val NAME_W = 170.dp
private val LEFT_W = NUMBER_W + LOGO_W + NAME_W + 36.dp

/** Times across the top (every half hour for two hours) with a marker for now. */
@Composable
private fun TimeHeader(start: Long) {
    val fmt = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val now = System.currentTimeMillis()
    Row(Modifier.fillMaxWidth().background(Color(0xFF101418)).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp)) {
        Text("Now", color = Accent, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(LEFT_W))
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).height(30.dp)) {
            val w = maxWidth
            for (i in 0 until 4) {
                val t = start + i * 30 * 60_000L
                Text(
                    fmt.format(Date(t)), color = QuietText, style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(start = w * (i / 4f)),
                )
            }
            // "Now" sits on its own strip under the times, so it never runs through them.
            val nowFrac = ((now - start).toFloat() / WINDOW_MS).coerceIn(0f, 1f)
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(6.dp).background(Color(0x22FFFFFF), RoundedCornerShape(3.dp)))
            Box(Modifier.align(Alignment.BottomStart).padding(start = (w * nowFrac - 5.dp).coerceAtLeast(0.dp)).size(10.dp, 6.dp).background(Accent, RoundedCornerShape(3.dp)))
        }
    }
}

@Composable
private fun ChannelRow(channel: TvChannel, programs: List<TvProgram>, start: Long, onFocused: () -> Unit = {}, onClick: () -> Unit) {
    val context = LocalContext.current
    val logo by produceState<ImageBitmap?>(initialValue = null, channel.id) {
        // Wait a moment: rows that fly past while scrolling fast are gone before any work starts.
        kotlinx.coroutines.delay(250)
        value = withContext(Dispatchers.IO) { runCatching { channel.logoUrl?.let { FreeTv.logo(context, it) } ?: LiveTv.logo(context, channel) }.getOrNull() }
    }
    val now = System.currentTimeMillis()
    val end = start + WINDOW_MS
    val current = programs.firstOrNull { it.start <= now && it.end > now }
    val fmt = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    var focused by remember { mutableStateOf(false) }
    Surface(
        border = focusRing(RoundedCornerShape(10.dp)),
        glow = focusGlow(),
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.01f),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color(0xFF1B222A), focusedContainerColor = Color(0xFF2B3A4E)),
        modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(channel.number, color = Accent, maxLines = 1, modifier = Modifier.width(NUMBER_W))
                Box(Modifier.padding(end = 12.dp).size(width = LOGO_W, height = 36.dp), contentAlignment = Alignment.Center) {
                    logo?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
                }
                Text(channel.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 24.dp).width(NAME_W))
                // Shows as blocks sized by running time across the two-hour window.
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).height(44.dp)) {
                    val w = maxWidth
                    val inWindow = programs.filter { it.end > start && it.start < end }
                    if (inWindow.isEmpty()) {
                        Box(
                            Modifier.fillMaxSize().padding(end = 2.dp).background(Color(0xFF232C36), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) { Text(channel.group?.let { "Live \u00b7 $it" } ?: "Live", color = QuietText, maxLines = 1) }
                    }
                    inWindow.forEach { p ->
                        val from = maxOf(p.start, start)
                        val to = minOf(p.end, end)
                        val x = w * ((from - start).toFloat() / WINDOW_MS)
                        val width = (w * ((to - from).toFloat() / WINDOW_MS) - 3.dp).coerceAtLeast(4.dp)
                        val onNow = p.start <= now && p.end > now
                        Column(
                            Modifier.padding(start = x).width(width).fillMaxSize()
                                .background(if (onNow) Color(0xFF2E3F57) else Color(0xFF232C36), RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(p.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                            val mins = ((p.end - p.start) / 60_000).toInt()
                            Text(
                                "${fmt.format(Date(p.start))}\u2013${fmt.format(Date(p.end))} \u00b7 $mins min" + if (onNow) " \u00b7 ${((p.end - now) / 60_000).coerceAtLeast(1)} left" else "",
                                color = QuietText, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
            // The highlighted channel shows what's on now as one scrolling line.
            val desc = current?.description
            if (focused && !desc.isNullOrBlank()) {
                Text(
                    desc,
                    color = Color(0xFFD5DEE8),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    modifier = Modifier.padding(start = LEFT_W, top = 4.dp).basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1_200, velocity = 45.dp),
                )
            }
        }
    }
}

/** Turns free channel sources on and off, and adds or removes the viewer's own playlists. */
@Composable
private fun FreeChannelsDialog(onDone: () -> Unit) {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val on = remember(version) { FreeTv.enabled(context) }
    val sources = remember(version) { FreeTv.allSources(context) }
    var adding by remember { mutableStateOf(0) }
    var newName by remember { mutableStateOf("") }
    var newM3u by remember { mutableStateOf("") }
    when (adding) {
        1 -> { NameDialog("Name for this playlist", "", onDone = { newName = it; adding = 2 }, onDismiss = { adding = 0 }); return }
        2 -> { NameDialog("Playlist (M3U) address", "https://", onDone = { newM3u = it.trim(); adding = 3 }, onDismiss = { adding = 0 }); return }
        3 -> {
            NameDialog("Guide (XMLTV) address, optional", "", onDone = {
                FreeTv.addCustom(context, newName.ifBlank { "My playlist" }, newM3u, it.trim().ifBlank { null })
                adding = 0; version++
            }, onDismiss = { adding = 0 })
            return
        }
    }
    ShiftDialog(title = "Free channels", onDismiss = onDone, width = 620.dp) { focus ->
        Text("Free, ad-supported channels that play inside Shift TV. No app or account needed.", color = QuietText)
        sources.forEachIndexed { i, src ->
            DialogButton("${src.name}: ${if (src.id in on) "On" else "Off"}", Modifier.focusRequesterIf(focus, i == 0)) {
                FreeTv.setEnabled(context, src.id, src.id !in on); version++
            }
            if (!src.builtIn) DialogButton("Remove ${src.name}") { FreeTv.removeCustom(context, src.id); version++ }
        }
        DialogButton("+  Add a playlist (M3U address)") { adding = 1 }
        DialogButton("Done") { onDone() }
    }
}

/** HDHomeRun tuners on the network: their channels, their own channel scan, and adding one by address. */
@Composable
private fun HdHomeRunDialog(onDone: () -> Unit) {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    var on by remember { mutableStateOf(HdHomeRun.enabled(context)) }
    val devices by produceState<List<HdHomeRun.Device>?>(null, version) {
        value = withContext(Dispatchers.IO) { HdHomeRun.devices(context, fresh = true) }
    }
    // While a tuner scans, ask it how far along it is every two seconds.
    var scanning by remember { mutableStateOf<HdHomeRun.Device?>(null) }
    var status by remember { mutableStateOf<HdHomeRun.Status?>(null) }
    androidx.compose.runtime.LaunchedEffect(scanning) {
        val d = scanning ?: return@LaunchedEffect
        kotlinx.coroutines.delay(1_500)
        while (true) {
            status = withContext(Dispatchers.IO) { HdHomeRun.status(d) }
            if (status?.scanning == false) { scanning = null; version++; break }
            kotlinx.coroutines.delay(2_000)
        }
    }
    if (adding) {
        NameDialog("HDHomeRun address (for example 192.168.1.50)", "", onDone = { if (it.isNotBlank()) HdHomeRun.addManual(context, it); adding = false; version++ }, onDismiss = { adding = false })
        return
    }
    ShiftDialog(title = "HDHomeRun", onDismiss = onDone, width = 640.dp) { focus ->
        Text("SiliconDust's network TV tuners. Shift TV finds them on your home network, scans with the tuner itself, and plays channels inside Shift TV.", color = QuietText)
        DialogButton("Show HDHomeRun channels in the guide: ${if (on) "On" else "Off"}", Modifier.focusRequesterIf(focus, true)) {
            on = !on; HdHomeRun.setEnabled(context, on)
        }
        val list = devices
        when {
            list == null -> Text("Looking on your network\u2026", color = Color.White)
            list.isEmpty() -> Text("No HDHomeRun found. Make sure it's plugged in and on the same network as the TV, or add it by address.", color = Color.White)
            else -> list.forEach { d ->
                Text("${d.name} \u00b7 ${d.tuners} tuners \u00b7 ${d.base.removePrefix("http://")}", color = Color.White, style = MaterialTheme.typography.titleMedium)
                val s = status
                if (scanning?.id == d.id) {
                    Text(if (s == null) "Starting the scan\u2026" else "Scanning\u2026 ${s.progress}% \u00b7 ${s.found} channels found", color = Accent)
                } else {
                    val sources by produceState(listOf("Antenna"), d.id, version) {
                        value = withContext(Dispatchers.IO) { HdHomeRun.status(d)?.sources?.ifEmpty { null } } ?: listOf("Antenna")
                    }
                    sources.forEach { src ->
                        DialogButton("Scan ${src.lowercase()} channels") {
                            Thread { if (HdHomeRun.startScan(d, src)) scanning = d }.start()
                        }
                    }
                }
            }
        }
        DialogButton("+  Add an HDHomeRun by address") { adding = true }
        DialogButton("Done") { onDone() }
    }
}

/** First-time Live TV setup: pick channel sources, import Fire TV's channels (scanning only if it has none). */
@Composable
private fun LiveTvSetup(onDone: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("shifttv", android.content.Context.MODE_PRIVATE) }
    var step by remember { mutableIntStateOf(1) }
    var version by remember { mutableIntStateOf(0) }
    var antenna by remember { mutableStateOf(prefs.getBoolean("livetv_antenna", true)) }
    val free = remember(version) { FreeTv.enabled(context) }
    var settingUp by remember { mutableStateOf(false) }
    var freeOpen by remember { mutableStateOf(false) }
    val first = remember { androidx.compose.ui.focus.FocusRequester() }
    var stepChanged by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(step) {
        if (stepChanged) runCatching { first.requestFocus() }
        stepChanged = true
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().background(PanelColor, RoundedCornerShape(16.dp))
            .verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(28.dp),
    ) {
        Text("Set up Live TV  \u00b7  step $step of 3", style = MaterialTheme.typography.labelLarge, color = Accent)
        when (step) {
            1 -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("Where should your channels come from?", style = MaterialTheme.typography.headlineSmall, color = Color.White, modifier = Modifier.weight(1f))
                    DialogButton("Next  \u2192", Modifier.width(160.dp)) { step = if (antenna) 2 else 3 }
                }
                Text("Choose any mix. Everything ends up in one guide; change it later with Set up.", color = QuietText)
                DialogButton("Fire TV channels (the antenna channels Fire TV scanned): ${if (antenna) "On" else "Off"}", Modifier.focusRequesterIf(first, true)) {
                    antenna = !antenna; prefs.edit().putBoolean("livetv_antenna", antenna).apply()
                }
                var hdhr by remember { mutableStateOf(HdHomeRun.enabled(context)) }
                DialogButton("HDHomeRun network tuner: ${if (hdhr) "On" else "Off"}") {
                    hdhr = !hdhr; HdHomeRun.setEnabled(context, hdhr)
                }
                Text("Free channels over the internet", color = QuietText, style = MaterialTheme.typography.labelLarge)
                FreeTv.allSources(context).chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { src ->
                            DialogButton("${src.name.substringBefore(" (")}: ${if (src.id in free) "On" else "Off"}", Modifier.weight(1f)) {
                                FreeTv.setEnabled(context, src.id, src.id !in free); version++
                            }
                        }
                        if (pair.size == 1) Box(Modifier.weight(1f))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DialogButton("+  Add your own playlist", Modifier.weight(1f)) { freeOpen = true }
                    DialogButton("Next  \u2192", Modifier.weight(1f)) { step = if (antenna) 2 else 3 }
                }
            }
            2 -> {
                // Fire TV may already have antenna channels (its own scan, or one before): look first,
                // and only ask for a scan when there are none.
                var found by remember { mutableStateOf<Int?>(null) }
                var check by remember { mutableIntStateOf(0) }
                val canRead = remember(version) { LiveTv.canRead(context) }
                androidx.compose.runtime.LaunchedEffect(check, canRead) {
                    found = null
                    found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { LiveTv.channels(context).count { it.source == LiveTv.FIRE_TV } }.getOrDefault(0)
                    }
                }
                when {
                    !canRead -> {
                        Text("Import your Fire TV channels", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                        Text("Bring in the antenna channels Fire TV has already scanned, so they're in the same guide as everything else. Fire TV keeps its channel list private, so this needs one-press setup once: turn on ADB debugging in Settings → My Fire TV → Developer options, choose Import, and choose OK when the TV asks to allow debugging (tick Always allow).", color = QuietText)
                        DialogButton("Import Fire TV channels", Modifier.focusRequesterIf(first, true)) { settingUp = true }
                        DialogButton("Skip for now") { step = 3 }
                    }
                    found == null -> {
                        Text("Looking for antenna channels\u2026", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                        DialogButton("Skip", Modifier.focusRequesterIf(first, true)) { step = 3 }
                    }
                    found!! > 0 -> {
                        Text("Fire TV channels imported", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                        Text("$found channels from Fire TV's last antenna scan are in your guide under Fire TV channels. To add stations later, scan in Fire TV's settings (Settings → Live TV → Channel Scan) and choose Refresh in Live TV.", color = QuietText)
                        DialogButton("Next", Modifier.focusRequesterIf(first, true)) { step = 3 }
                    }
                    else -> {
                        Text("No Fire TV channels found", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                        Text(
                            "Shift TV can read Fire TV's channel list, but it has no antenna channels in it.\n" +
                                "Scan in Fire TV's own settings (Settings → Live TV → Channel Scan), come back here and choose Check again. " +
                                "If Fire TV's Live TV shows channels and this still finds none, send a photo of Advanced → Testing.",
                            color = QuietText,
                        )
                        DialogButton("Check again", Modifier.focusRequesterIf(first, true)) { check++ }
                        DialogButton("Skip") { step = 3 }
                    }
                }
                DialogButton("Back") { step = 1 }
            }
            else -> {
                Text("You're all set", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                Text(
                    listOfNotNull(
                        if (antenna) LiveTv.FIRE_TV else null,
                        *FreeTv.allSources(context).filter { it.id in free }.map { it.name }.toTypedArray(),
                    ).joinToString(", ").ifEmpty { "No sources chosen yet" } + " will show in the guide. Free channels load the first time (a few seconds).",
                    color = QuietText,
                )
                DialogButton("Open the guide", Modifier.focusRequesterIf(first, true)) { onDone() }
                DialogButton("Back") { step = 1 }
            }
        }
    }
    if (settingUp) OnePressSetupDialog { settingUp = false; version++ }
    if (freeOpen) FreeChannelsDialog { freeOpen = false; version++ }
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        border = focusRing(RoundedCornerShape(20.dp)),
        glow = focusGlow(),
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(20.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Accent else Color(0xFF2A333D),
            focusedContainerColor = if (selected) Accent else Color(0xFFE8EEF6),
            contentColor = Color.White,
            focusedContentColor = if (selected) Color.White else Color(0xFF101418),
        ),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
    }
}

/**
 * The corner preview, like the 1990s TV Guide channel: plays the highlighted channel small and
 * quiet. Free channels use Shift's video player; antenna channels use the TV's tuner.
 */
@Composable
private fun PreviewWindow(channel: TvChannel?) {
    val context = LocalContext.current
    // Only play while the guide is on screen: opening a channel full screen (or leaving Shift)
    // pauses the guide, and the preview must go quiet or the two play over each other.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var visible by remember { mutableStateOf(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) }
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> visible = false
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> visible = true
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    if (!visible) {
        Box(Modifier.size(width = 288.dp, height = 162.dp).background(Color.Black, RoundedCornerShape(8.dp)))
        return
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(width = 288.dp, height = 162.dp).background(Color.Black, RoundedCornerShape(8.dp)),
    ) {
        when {
            channel == null -> Text("Preview", color = QuietText, style = MaterialTheme.typography.labelMedium)
            channel.stream != null -> {
                var failed by remember(channel.id) { mutableStateOf(false) }
                val player = remember {
                    freeTvPlayer(context).apply { volume = 0.35f; playWhenReady = true }
                }
                androidx.compose.runtime.DisposableEffect(channel.id) {
                    val l = object : androidx.media3.common.Player.Listener {
                        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                            failed = true
                            channel.stream?.let { FreeTv.markDead(context, it) }
                        }
                    }
                    player.addListener(l)
                    onDispose { player.removeListener(l) }
                }
                androidx.compose.runtime.DisposableEffect(Unit) { onDispose { player.release() } }
                androidx.compose.runtime.LaunchedEffect(channel.id) {
                    player.setMediaItem(freeTvItem(channel.stream))
                    player.prepare()
                }
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { ctx -> androidx.media3.ui.PlayerView(ctx).apply { useController = false; this.player = player } },
                    modifier = Modifier.fillMaxSize(),
                )
                if (failed) Text("Not available right now", color = QuietText, style = MaterialTheme.typography.labelMedium)
            }
            else -> {
                val tv = remember { android.media.tv.TvView(context) }
                androidx.compose.runtime.DisposableEffect(Unit) { onDispose { runCatching { tv.reset() } } }
                androidx.compose.runtime.LaunchedEffect(channel.id) {
                    runCatching { tv.tune(channel.inputId, android.media.tv.TvContract.buildChannelUri(channel.id)) }
                }
                androidx.compose.ui.viewinterop.AndroidView(factory = { tv }, modifier = Modifier.fillMaxSize())
            }
        }
        if (channel != null) {
            Text(
                "${channel.number}  ${channel.name}",
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0xAA000000)).padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}
