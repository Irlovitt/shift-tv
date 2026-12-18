@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The Movies tab: set up once (like Music), then rows of movies with posters, played in Shift. */
@Composable
fun MoviesTab(refreshKey: Int) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("shifttv", android.content.Context.MODE_PRIVATE) }
    var setupDone by remember { mutableStateOf(prefs.getBoolean("movies_setup_done", false)) }
    var version by remember { mutableIntStateOf(0) }
    var details by remember { mutableStateOf<Movie?>(null) }
    if (!setupDone) {
        MoviesSetup { prefs.edit().putBoolean("movies_setup_done", true).apply(); setupDone = true; version++ }
        return
    }
    val shares = remember(version, refreshKey) { MusicFiles.shares(context) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(bottom = 48.dp), modifier = Modifier.fillMaxSize()) {
        item(key = "top") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                DialogButton("Set up Movies", Modifier.width(190.dp)) { prefs.edit().putBoolean("movies_setup_done", false).apply(); setupDone = false }
                Text("Movies from Plex, Jellyfin, Emby, USB, this TV and your network shares.", color = QuietText, style = MaterialTheme.typography.labelMedium)
            }
        }
        if (Plex.isConnected(context)) item(key = "plex") { PlexRows("movie", refreshKey + version) }
        listOf(Servers.jellyfin, Servers.emby).filter { it.isConnected(context) }.forEach { s -> item(key = s.id) { PlexRows("movie", refreshKey + version, s) } }
        if (prefs.getBoolean("movies_local", true)) item(key = "local") { MovieRow("On USB and this TV", refreshKey, onOpen = { details = it }) { Movies.local(context) } }
        shares.forEach { sh -> item(key = "sh_${sh.host}_${sh.share}_${sh.path}") { MovieRow("${sh.name} (network)", refreshKey, onOpen = { details = it }) { Movies.fromShare(context, sh) } } }
        item(key = "empty") {
            Text("Nothing here yet? Put movies on a USB stick (or in a Movies folder), or add a network share in Set up Movies.", color = QuietText, style = MaterialTheme.typography.labelMedium)
        }
    }
    details?.let { m -> MovieDetails(m) { details = null } }
}

@Composable
private fun MovieRow(title: String, key: Int, onOpen: ((Movie) -> Unit)? = null, load: () -> List<Movie>) {
    var open by remember { mutableStateOf<Movie?>(null) }
    val movies by produceState<List<Movie>?>(initialValue = null, title, key) {
        value = withContext(Dispatchers.IO) { runCatching(load).getOrDefault(emptyList()) }
    }
    val list = movies ?: return
    if (list.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp).height(1.dp).background(Color(0x33FFFFFF)))
        Text("$title · ${list.size}", style = MaterialTheme.typography.titleMedium, color = Color.White)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 40.dp)) {
            items(list, key = { it.file.uri }) { m -> PosterTile(m) { if (onOpen != null) onOpen(m) else open = m } }
        }
    }
    open?.let { m -> MovieDetails(m) { open = null } }
}

@Composable
private fun PosterTile(m: Movie, onClick: () -> Unit) {
    val context = LocalContext.current
    val poster by produceState<ImageBitmap?>(null, m.file.uri) {
        value = withContext(Dispatchers.IO) { Movies.info(context, m).posterUrl?.let { FreeTv.logo(context, it) } }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.width(130.dp)) {
        Surface(
            border = focusRing(RoundedCornerShape(8.dp)),
            glow = focusGlow(),
            onClick = onClick,
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
            colors = ClickableSurfaceDefaults.colors(containerColor = PanelColor, focusedContainerColor = PanelColor),
            modifier = Modifier.size(width = 130.dp, height = 195.dp),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                val p = poster
                if (p != null) Image(p, m.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Text(m.name, color = Color.White, textAlign = TextAlign.Center, maxLines = 5, modifier = Modifier.padding(10.dp))
            }
        }
        Text(m.name + (m.year?.let { " ($it)" } ?: ""), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
    }
}

/** A movie's page: poster, year, description, Play / Resume / Start over. */
@Composable
private fun MovieDetails(m: Movie, onClose: () -> Unit) {
    val context = LocalContext.current
    val info by produceState<MovieInfo?>(null, m.file.uri) { value = withContext(Dispatchers.IO) { Movies.info(context, m) } }
    val poster by produceState<ImageBitmap?>(null, info?.posterUrl) {
        value = withContext(Dispatchers.IO) { info?.posterUrl?.let { FreeTv.logo(context, it) } }
    }
    val resume = remember { Movies.resumeAt(context, m.file.uri) }
    val play = remember { FocusRequester() }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(36.dp),
            modifier = Modifier.fillMaxSize().background(Color(0xF7101418)).padding(horizontal = 64.dp, vertical = 48.dp),
        ) {
            Box(Modifier.size(width = 280.dp, height = 420.dp).background(PanelColor, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                poster?.let { Image(it, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) } ?: Text(m.name, color = Color.White)
            }
            Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text(m.name, style = MaterialTheme.typography.displaySmall, color = Color.White)
                info?.year?.let { Text(it, color = Accent, style = MaterialTheme.typography.titleMedium) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (resume > 0) {
                        DialogButton("Resume (${resume / 60_000} min in)", Modifier.width(260.dp).focusRequesterIf(play, true)) { onClose(); VideoPlayerActivity.start(context, m.file.uri, title = m.name, art = info?.posterUrl) }
                        DialogButton("Start over", Modifier.width(180.dp)) { onClose(); VideoPlayerActivity.start(context, m.file.uri, fromStart = true, title = m.name, art = info?.posterUrl) }
                    } else {
                        DialogButton("Play", Modifier.width(200.dp).focusRequesterIf(play, true)) { onClose(); VideoPlayerActivity.start(context, m.file.uri, title = m.name, art = info?.posterUrl) }
                    }
                    DialogButton("Back", Modifier.width(140.dp)) { onClose() }
                }
                Text(info?.description ?: if (info == null) "Looking up this movie…" else "No description found.", color = Color.White, maxLines = 12, overflow = TextOverflow.Ellipsis)
                if (info?.description != null) Text("Description from Wikipedia (CC BY-SA 4.0)", color = QuietText, style = MaterialTheme.typography.labelMedium)
                Text(m.file.title, color = QuietText, style = MaterialTheme.typography.labelMedium)
            }
        }
        LaunchedEffect(Unit) { runCatching { play.requestFocus() } }
    }
}

/** First-time Movies setup: where movies come from. */
@Composable
private fun MoviesSetup(onDone: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("shifttv", android.content.Context.MODE_PRIVATE) }
    var version by remember { mutableIntStateOf(0) }
    val shares = remember(version) { MusicFiles.shares(context) }
    var adding by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var plexConnect by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    if (plexConnect) PlexConnectDialog { plexConnect = false; version++ }
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth().background(PanelColor, RoundedCornerShape(16.dp)).verticalScroll(rememberScrollState()).padding(28.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Set up Movies", style = MaterialTheme.typography.headlineSmall, color = Color.White, modifier = Modifier.weight(1f))
            DialogButton("Done  →", Modifier.width(160.dp)) { onDone() }
        }
        Text("Choose where your movies come from. Change it any time with Set up Movies.", color = QuietText)
        Text("Your movies", color = Accent, style = MaterialTheme.typography.labelLarge)
        val local = prefs.getBoolean("movies_local", true)
        DialogButton("Movies on USB and this TV (MKV, MP4 and more): ${if (local) "On" else "Off"}", Modifier.focusRequesterIf(first, true)) {
            prefs.edit().putBoolean("movies_local", !local).apply(); version++
        }
        Text("Network shares (also used by Music)", color = Accent, style = MaterialTheme.typography.labelLarge)
        shares.forEach { sh -> Text("• ${sh.name}  (\\\\${sh.host}\\${sh.share})", color = Color.White) }
        DialogButton("+  Add a network share (Windows, Mac or NAS folder)") { adding = true }
        Text("Media servers", color = Accent, style = MaterialTheme.typography.labelLarge)
        if (Plex.isConnected(context)) {
            DialogButton("Plex: connected to ${Plex.serverName(context)} \u2014 disconnect") { Plex.disconnect(context); version++ }
        } else DialogButton("Plex: connect") { plexConnect = true }
        OtherServerButtons(music = false) { version++ }
        DialogButton("Done  →") { onDone() }
    }
    if (adding) AddShareFlow { adding = false; version++ }
    note?.let { name ->
        ShiftDialog(title = name, onDismiss = { note = null }) { focus ->
            Text("Jellyfin and Emby sign-in come next, the same way Plex works now. Their apps work today from the Apps tab.", color = Color.White)
            DialogButton("OK", Modifier.focusRequesterIf(focus, true)) { note = null }
        }
    }
}
