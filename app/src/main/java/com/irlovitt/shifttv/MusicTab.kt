@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import kotlinx.coroutines.launch
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/** The Music tab: your music (USB, network shares) and live music, set up once like Live TV. */
@Composable
fun MusicTab(refreshKey: Int) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("shifttv", android.content.Context.MODE_PRIVATE) }
    var setupDone by remember { mutableStateOf(prefs.getBoolean("music_setup_done", false)) }
    var version by remember { mutableIntStateOf(0) }
    if (!setupDone) {
        MusicSetup { prefs.edit().putBoolean("music_setup_done", true).apply(); setupDone = true; version++ }
        return
    }
    val favorites by produceState(initialValue = emptyList<Station>(), refreshKey, version) {
        value = withContext(Dispatchers.IO) { Radio.favorites(context) }
    }
    val genres = remember(version) { prefs.getStringSet("music_genres", Radio.genres.map { it.second }.toSet()) ?: emptySet() }
    val shares = remember(version) { MusicFiles.shares(context) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(bottom = 48.dp), modifier = Modifier.fillMaxSize()) {
        item(key = "top") {
            androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                DialogButton("Set up Music", Modifier.width(180.dp)) { prefs.edit().putBoolean("music_setup_done", false).apply(); setupDone = false }
                Text("Press a station to listen. Up and Down change station; an album plays in order.", color = QuietText, style = MaterialTheme.typography.labelMedium)
            }
        }
        if (Plex.isConnected(context)) item(key = "plex") { PlexRows("artist", refreshKey + version) }
        listOf(Servers.jellyfin, Servers.emby, Subsonic).filter { it.isConnected(context) }.forEach { s -> item(key = s.id) { PlexRows("artist", refreshKey + version, s) } }
        if (favorites.isNotEmpty()) item(key = "fav") { StationRow("Your favorite stations", favorites) }
        if (prefs.getBoolean("music_local", true)) item(key = "local") {
            AlbumRow("Music on USB and this TV") { MusicFiles.local(context) }
        }
        shares.forEach { sh -> item(key = "share_${sh.host}_${sh.share}_${sh.path}") { AlbumRow("${sh.name} (network)") { MusicFiles.shareTracks(context, sh) } } }
        if (prefs.getBoolean("music_soma", true)) item(key = "soma") { LoadedRow("SomaFM \u00b7 ad-free, listener supported") { Radio.soma(context) } }
        if (prefs.getBoolean("music_popular", true)) item(key = "popular") { LoadedRow("Popular stations") { Radio.stations(context, null) } }
        Radio.genres.filter { it.second in genres }.forEach { (label, tag) ->
            item(key = "g_$tag") { LoadedRow(label) { Radio.stations(context, tag) } }
        }
    }
}

/** A row of folders (albums); pressing one plays it in order. Hidden when there's no music. */
@Composable
private fun AlbumRow(title: String, load: () -> Map<String, List<Track>>) {
    val context = LocalContext.current
    val albums by produceState<Map<String, List<Track>>?>(initialValue = null, title) {
        value = withContext(Dispatchers.IO) { runCatching(load).getOrDefault(emptyMap()) }
    }
    val a = albums ?: return
    if (a.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Divider()
        Text("$title \u00b7 ${a.size} albums", style = MaterialTheme.typography.titleMedium, color = Color.White)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 40.dp)) {
            items(a.entries.toList(), key = { it.key + it.value.size }) { (name, tracks) ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.width(140.dp)) {
                    Surface(
                        border = focusRing(RoundedCornerShape(10.dp)),
                        glow = focusGlow(),
                        onClick = { MusicPlayerActivity.start(context, tracks) },
                        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
                        colors = ClickableSurfaceDefaults.colors(containerColor = Color(0xFF2A2340), focusedContainerColor = Color(0xFF3A2F5C)),
                        modifier = Modifier.size(140.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize().padding(10.dp)) {
                            Text(name, color = Color.White, textAlign = TextAlign.Center, maxLines = 4)
                        }
                    }
                    Text("${tracks.size} songs", color = QuietText, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/** First-time Music setup: radio choices, genre rows, USB music, network shares and servers. */
@Composable
private fun MusicSetup(onDone: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("shifttv", android.content.Context.MODE_PRIVATE) }
    var version by remember { mutableIntStateOf(0) }
    fun flag(key: String) = prefs.getBoolean(key, true)
    fun toggle(key: String) { prefs.edit().putBoolean(key, !flag(key)).apply(); version++ }
    val genres = remember(version) { prefs.getStringSet("music_genres", Radio.genres.map { it.second }.toSet()) ?: emptySet() }
    val shares = remember(version) { MusicFiles.shares(context) }
    var genresOpen by remember { mutableStateOf(false) }
    var addingShare by remember { mutableStateOf(false) }
    var serverNote by remember { mutableStateOf<String?>(null) }
    var plexConnect by remember { mutableStateOf(false) }
    if (plexConnect) PlexConnectDialog { plexConnect = false; version++ }
    val first = remember { androidx.compose.ui.focus.FocusRequester() }

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth().background(PanelColor, RoundedCornerShape(16.dp))
            .verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(28.dp),
    ) {
        androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Set up Music", style = MaterialTheme.typography.headlineSmall, color = Color.White, modifier = Modifier.weight(1f))
            DialogButton("Done  \u2192", Modifier.width(160.dp)) { onDone() }
        }
        Text("Choose what the Music tab shows. Change it any time with Set up Music.", color = QuietText)

        Text("Live music (free radio)", color = Accent, style = MaterialTheme.typography.labelLarge)
        DialogButton("SomaFM (ad-free channels): ${if (flag("music_soma")) "On" else "Off"}", Modifier.focusRequesterIf(first, true)) { toggle("music_soma") }
        DialogButton("Popular stations: ${if (flag("music_popular")) "On" else "Off"}") { toggle("music_popular") }
        DialogButton("Genre rows: ${genres.size} of ${Radio.genres.size} shown \u2014 choose") { genresOpen = true }

        Text("Your music", color = Accent, style = MaterialTheme.typography.labelLarge)
        DialogButton("Music on USB and this TV (FLAC, MP3 and more): ${if (flag("music_local")) "On" else "Off"}") { toggle("music_local") }
        shares.forEach { sh ->
            DialogButton("Remove network share: ${sh.name}  (\\\\${sh.host}\\${sh.share})") {
                MusicFiles.saveShares(context, MusicFiles.shares(context).filter { it != sh }); version++
            }
        }
        DialogButton("+  Add a network share (Windows, Mac or NAS folder)") { addingShare = true }

        Text("Music servers", color = Accent, style = MaterialTheme.typography.labelLarge)
        if (Plex.isConnected(context)) {
            DialogButton("Plex: connected to ${Plex.serverName(context)} \u2014 disconnect") { Plex.disconnect(context); version++ }
        } else DialogButton("Plex: connect") { plexConnect = true }
        OtherServerButtons(music = true) { version++ }
        DialogButton("Done  \u2192") { onDone() }
    }

    if (genresOpen) ShiftDialog(title = "Genre rows", onDismiss = { genresOpen = false }, width = 560.dp) { focus ->
        Radio.genres.forEachIndexed { i, (label, tag) ->
            DialogButton("$label: ${if (tag in genres) "Shown" else "Hidden"}", Modifier.focusRequesterIf(focus, i == 0)) {
                val now = genres.toMutableSet().apply { if (tag in this) remove(tag) else add(tag) }
                prefs.edit().putStringSet("music_genres", now).apply(); version++
            }
        }
        DialogButton("Done") { genresOpen = false }
    }
    if (addingShare) AddShareFlow { addingShare = false; version++ }
    serverNote?.let { name ->
        ShiftDialog(title = name, onDismiss = { serverNote = null }) { focus ->
            Text("$name sign-in comes next, the same way Plex works now. Its app works today from the Apps tab.", color = Color.White)
            DialogButton("OK", Modifier.focusRequesterIf(focus, true)) { serverNote = null }
        }
    }
}

/** Asks for a share's address, folder and sign-in, tests it, and saves it. */
@Composable
internal fun AddShareFlow(onDone: () -> Unit) {
    val context = LocalContext.current
    var step by remember { mutableIntStateOf(0) }
    var host by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    when (step) {
        0 -> NameDialog("Computer or NAS address (like 192.168.8.20), or a full path like \\\\192.168.8.20\\Media\\Movies", "", onDone = {
            // A full path (\\host\share\sub or smb://host/share/sub) answers the folder question too.
            val parts = it.trim().removePrefix("smb://").replace('\\', '/').trim('/').split('/').filter { p -> p.isNotBlank() }
            host = parts.firstOrNull().orEmpty()
            if (parts.size > 1) { folder = parts.drop(1).joinToString("/"); step = 2 } else step = 1
        }, onDismiss = onDone)
        1 -> NameDialog("Shared folder, with subfolders if you like (Media or Media/Movies/4K)", "", onDone = { folder = it.trim().trim('/', '\\'); step = 2 }, onDismiss = onDone)
        2 -> NameDialog("User name (leave blank for guest)", "", onDone = { user = it.trim(); step = if (user.isBlank()) 4 else 3 }, onDismiss = onDone)
        3, 4 -> {
            if (step == 3) NameDialog("Password", "", onDone = { pw ->
                step = 4
                val parts = folder.replace('\\', '/').split('/')
                val share = MusicShare(parts.first(), host, parts.first(), parts.drop(1).joinToString("/"), user, pw)
                testing = true
                scope.launch {
                    result = withContext(Dispatchers.IO) { MusicFiles.test(share) }
                    if (result == null) MusicFiles.saveShares(context, MusicFiles.shares(context) + share)
                    testing = false
                }
            }, onDismiss = onDone)
            else {
                if (!testing && result == null && user.isBlank()) {
                    androidx.compose.runtime.LaunchedEffect(Unit) {
                        val parts = folder.replace('\\', '/').split('/')
                        val share = MusicShare(parts.first(), host, parts.first(), parts.drop(1).joinToString("/"), "", "")
                        testing = true
                        result = withContext(Dispatchers.IO) { MusicFiles.test(share) }
                        if (result == null) MusicFiles.saveShares(context, MusicFiles.shares(context) + share)
                        testing = false
                        if (result == null) result = ""
                    }
                }
                ShiftDialog(title = "Network share", onDismiss = onDone) { focus ->
                    Text(
                        when {
                            testing -> "Checking \\\\$host\\$folder\u2026"
                            result.isNullOrEmpty() -> "Connected. Its music appears in the Music tab."
                            else -> result!!
                        },
                        color = Color.White,
                    )
                    if (!testing) DialogButton("OK", Modifier.focusRequesterIf(focus, true)) { onDone() }
                }
            }
        }
    }
}

@Composable
private fun LoadedRow(title: String, first: Boolean = false, load: () -> List<Station>) {
    val stations by produceState<List<Station>?>(initialValue = null, title) {
        value = withContext(Dispatchers.IO) { runCatching(load).getOrDefault(emptyList()) }
    }
    val list = stations
    when {
        list == null -> Column {
            if (!first) Divider()
            Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
            Text("Loading…", color = QuietText)
        }
        list.isEmpty() -> {}
        else -> StationRow(title, list, first)
    }
}

@Composable
private fun Divider() = Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp).height(1.dp).background(Color(0x33FFFFFF)))

@Composable
private fun StationRow(title: String, stations: List<Station>, first: Boolean = false) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!first) Divider()
        Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 40.dp)) {
            items(stations, key = { it.id }) { s -> StationTile(s) { RadioPlayerActivity.start(context, stations, s) } }
        }
    }
}

@Composable
private fun StationTile(station: Station, onClick: () -> Unit) {
    val context = LocalContext.current
    val logo by produceState<ImageBitmap?>(initialValue = null, station.id) {
        value = withContext(Dispatchers.IO) { station.logo?.let { FreeTv.logo(context, it) } }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.width(140.dp)) {
        Surface(
            border = focusRing(RoundedCornerShape(10.dp)),
            glow = focusGlow(),
            onClick = onClick,
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
            colors = ClickableSurfaceDefaults.colors(containerColor = PanelColor, focusedContainerColor = PanelColor),
            modifier = Modifier.size(140.dp),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                val l = logo
                if (l != null) Image(l, station.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(12.dp))
                else Text(station.name, color = Color.White, textAlign = TextAlign.Center, maxLines = 3, modifier = Modifier.padding(10.dp))
            }
        }
        Text(station.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
    }
}
