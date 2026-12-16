@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shift

import androidx.compose.foundation.Image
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
    var reload by remember { mutableIntStateOf(0) }
    var settingUp by remember { mutableStateOf(false) }
    var freeOpen by remember { mutableStateOf(false) }
    val data by produceState<Pair<List<TvChannel>, Map<Long, List<TvProgram>>>?>(initialValue = null, reload, refreshKey) {
        value = withContext(Dispatchers.IO) {
            val fire = runCatching { LiveTv.channels(context) }.getOrDefault(emptyList())
            val firePrograms = runCatching { LiveTv.programs(context) }.getOrDefault(emptyMap())
            val free = runCatching { FreeTv.channels(context) }.getOrDefault(emptyList())
            val freePrograms = runCatching { FreeTv.programs(context, free) }.getOrDefault(emptyMap())
            (fire + free.map { it.tv }) to (firePrograms + freePrograms)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DialogButton("Scan antenna channels", Modifier.width(260.dp)) { Antenna.scan(context) }
            DialogButton("Refresh guide", Modifier.width(200.dp)) { reload++ }
            DialogButton("Free channels", Modifier.width(200.dp)) { freeOpen = true }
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
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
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
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.01f),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color(0xFF1B222A), focusedContainerColor = Color(0xFF2B3A4E)),
        modifier = Modifier.fillMaxWidth(),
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
