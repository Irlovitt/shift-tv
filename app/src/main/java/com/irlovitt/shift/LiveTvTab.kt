@file:OptIn(ExperimentalTvMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.irlovitt.shift

import androidx.compose.foundation.Image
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
    val prefs = remember { context.getSharedPreferences("shift", android.content.Context.MODE_PRIVATE) }
    var setupDone by remember { mutableStateOf(prefs.getBoolean("livetv_setup_done", false)) }
    if (!setupDone) {
        LiveTvSetup { prefs.edit().putBoolean("livetv_setup_done", true).apply(); setupDone = true }
        return
    }
    var reload by remember { mutableIntStateOf(0) }
    var settingUp by remember { mutableStateOf(false) }
    var freeOpen by remember { mutableStateOf(false) }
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
            (fire + free.map { it.tv }) to (firePrograms + freePrograms)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DialogButton("Scan antenna channels", Modifier.width(260.dp).focusRequesterIf(topButton, true)) { Antenna.scan(context) }
            DialogButton("Refresh guide", Modifier.width(200.dp)) { reload++ }
            DialogButton("Free channels", Modifier.width(200.dp)) { freeOpen = true }
            DialogButton("Set up Live TV", Modifier.width(200.dp)) { prefs.edit().putBoolean("livetv_setup_done", false).apply(); setupDone = false }
            if (!SelfSetup.isSetUp(context)) DialogButton("Set up with one press", Modifier.width(260.dp)) { settingUp = true }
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
                    (if (!SelfSetup.isSetUp(context)) "Fire TV keeps its channel list private. Choose Set up with one press so Shift can read it.\n" else "") +
                        "No antenna channels yet? Connect the antenna, choose Scan antenna channels and wait for the scan to finish, then choose Refresh guide.\n" +
                        "Free channels (Pluto TV, Samsung TV Plus) need an internet connection; choose Free channels to turn sources on or add your own playlist.",
                    color = QuietText,
                )
            }
            else -> {
                val (channels, programs) = d
                val bySource = channels.groupBy { if (it.group != null) "${it.source}  \u00b7  ${it.group}" else it.source }
                Text(
                    "${channels.size} channels from Fire TV" + if (programs.isEmpty()) " · no listings yet (they fill in after a scan or once the app updates its guide)" else "",
                    color = QuietText, style = MaterialTheme.typography.labelMedium,
                )
                Text("Tip: press Up twice quickly to jump back to the top.", color = QuietText, style = MaterialTheme.typography.labelSmall)
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 40.dp),
                    // Up twice quickly: back to the top of the guide.
                    modifier = Modifier.onPreviewKeyEvent { e ->
                        if (e.nativeKeyEvent.action != android.view.KeyEvent.ACTION_DOWN || e.nativeKeyEvent.keyCode != android.view.KeyEvent.KEYCODE_DPAD_UP) return@onPreviewKeyEvent false
                        val now = android.os.SystemClock.uptimeMillis()
                        val double = now - lastUp < 400
                        lastUp = now
                        if (double && e.nativeKeyEvent.repeatCount == 0) {
                            scope.launch { listState.scrollToItem(0); runCatching { topButton.requestFocus() } }
                            true
                        } else false
                    },
                ) {
                    bySource.forEach { (source, list) ->
                        item(key = "h_$source") {
                            Column {
                                Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp).height(1.dp).background(Color(0x33FFFFFF)))
                                Text(source, style = MaterialTheme.typography.titleMedium, color = Color.White)
                            }
                        }
                        items(list, key = { it.id }) { ch ->
                            ChannelRow(ch, programs[ch.id].orEmpty()) {
                                if (ch.stream != null) {
                                    StreamPlayerActivity.lineup = channels.filter { it.source == ch.source && it.stream != null }
                                    StreamPlayerActivity.guide = programs
                                }
                                LiveTv.watch(context, ch)
                            }
                        }
                    }
                }
            }
        }
    }
    if (settingUp) OnePressSetupDialog { settingUp = false; reload++ }
    if (freeOpen) FreeChannelsDialog { freeOpen = false; reload++ }
}

@Composable
private fun ChannelRow(channel: TvChannel, programs: List<TvProgram>, onClick: () -> Unit) {
    val context = LocalContext.current
    val logo by produceState<ImageBitmap?>(initialValue = null, channel.id) {
        value = withContext(Dispatchers.IO) { channel.logoUrl?.let { FreeTv.logo(context, it) } ?: LiveTv.logo(context, channel) }
    }
    val now = System.currentTimeMillis()
    val current = programs.firstOrNull { it.start <= now && it.end > now }
    val next = programs.firstOrNull { it.start >= (current?.end ?: now) }
    val fmt = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.01f),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color(0xFF1B222A), focusedContainerColor = Color(0xFF2B3A4E)),
        modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(channel.number, color = Accent, modifier = Modifier.width(64.dp))
            Box(Modifier.size(width = 72.dp, height = 40.dp), contentAlignment = Alignment.Center) {
                logo?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
            }
            Text(channel.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(220.dp))
            Column(Modifier.weight(1f)) {
                Text(current?.title ?: "No listing", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                current?.let {
                    val left = ((it.end - now) / 60_000).coerceAtLeast(1)
                    Text("$left min left", color = QuietText, style = MaterialTheme.typography.labelMedium)
                }
                // The highlighted channel shows what's on as one scrolling line.
                val desc = current?.description
                if (focused && !desc.isNullOrBlank()) {
                    Text(
                        desc,
                        color = Color(0xFFD5DEE8),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1_200, velocity = 45.dp),
                    )
                }
            }
            Column(Modifier.width(260.dp)) {
                next?.let {
                    Text("Next: ${it.title}", color = QuietText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(fmt.format(Date(it.start)), color = QuietText, style = MaterialTheme.typography.labelMedium)
                }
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
        Text("Free, ad-supported channels that play inside Shift. No app or account needed.", color = QuietText)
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

/** First-time Live TV setup: pick channel sources, scan the antenna, let Shift read Fire TV's list. */
@Composable
private fun LiveTvSetup(onDone: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("shift", android.content.Context.MODE_PRIVATE) }
    var step by remember { mutableIntStateOf(1) }
    var version by remember { mutableIntStateOf(0) }
    var antenna by remember { mutableStateOf(prefs.getBoolean("livetv_antenna", true)) }
    val free = remember(version) { FreeTv.enabled(context) }
    var settingUp by remember { mutableStateOf(false) }
    var freeOpen by remember { mutableStateOf(false) }
    val first = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(step) { runCatching { first.requestFocus() } }

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().background(PanelColor, RoundedCornerShape(16.dp)).padding(28.dp),
    ) {
        Text("Set up Live TV  \u00b7  step $step of 3", style = MaterialTheme.typography.labelLarge, color = Accent)
        when (step) {
            1 -> {
                Text("Where should your channels come from?", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                Text("Choose any mix. Everything ends up in one guide, and you can change this later with Set up Live TV.", color = QuietText)
                DialogButton("Antenna (the TV's built-in tuner): ${if (antenna) "On" else "Off"}", Modifier.focusRequesterIf(first, true)) {
                    antenna = !antenna; prefs.edit().putBoolean("livetv_antenna", antenna).apply()
                }
                FreeTv.allSources(context).forEach { src ->
                    DialogButton("${src.name} (free, over the internet): ${if (src.id in free) "On" else "Off"}") {
                        FreeTv.setEnabled(context, src.id, src.id !in free); version++
                    }
                }
                DialogButton("+  Add your own playlist (M3U)") { freeOpen = true }
                DialogButton("Next") { step = if (antenna) 2 else 3 }
            }
            2 -> {
                Text("Scan for antenna channels", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                Text(
                    "1. Connect the antenna to the TV's ANT/Cable input.\n" +
                        "2. Choose Scan now. The TV's scan takes a few minutes; press Back or Home when it finishes to return here.\n" +
                        "3. Already scanned? Choose Next.",
                    color = QuietText,
                )
                DialogButton("Scan now", Modifier.focusRequesterIf(first, true)) { Antenna.scan(context) }
                if (!SelfSetup.isSetUp(context)) {
                    Text("Shift also needs permission to read Fire TV's channel list:", color = QuietText)
                    DialogButton("Allow with one press") { settingUp = true }
                }
                DialogButton("Next") { step = 3 }
                DialogButton("Back") { step = 1 }
            }
            else -> {
                Text("You're all set", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                Text(
                    listOfNotNull(
                        if (antenna) "Antenna channels" else null,
                        *FreeTv.allSources(context).filter { it.id in free }.map { it.name }.toTypedArray(),
                    ).joinToString(", ").ifEmpty { "No sources chosen yet" } + " will show in the guide. Free channels load the first time (a few seconds).",
                    color = QuietText,
                )
                DialogButton("Open the guide", Modifier.focusRequesterIf(first, true)) { onDone() }
                DialogButton("Back") { step = 1 }
            }
        }
    }
    if (settingUp) OnePressSetupDialog { settingUp = false }
    if (freeOpen) FreeChannelsDialog { freeOpen = false; version++ }
}
