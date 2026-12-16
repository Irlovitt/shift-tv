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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Sign in to Plex with a code shown on the TV, then pick a server. */
@Composable
fun PlexConnectDialog(onDone: (Boolean) -> Unit) {
    val context = LocalContext.current
    var code by remember { mutableStateOf<String?>(null) }
    var servers by remember { mutableStateOf<List<Plex.Server>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val pin = withContext(Dispatchers.IO) { runCatching { Plex.startSignIn(context) }.getOrNull() }
        if (pin == null) { message = "Couldn't reach plex.tv. Check the internet connection."; return@LaunchedEffect }
        code = pin.second
        // Wait for the code to be entered at plex.tv/link (codes last about 15 minutes).
        repeat(450) {
            delay(2_000)
            val tok = withContext(Dispatchers.IO) { runCatching { Plex.checkSignIn(context, pin.first) }.getOrNull() }
            if (tok != null) {
                servers = withContext(Dispatchers.IO) { runCatching { Plex.servers(context) }.getOrDefault(emptyList()) }
                return@LaunchedEffect
            }
        }
        message = "The code expired. Close this and try again."
    }
    ShiftDialog(title = "Connect Plex", onDismiss = { onDone(Plex.isConnected(context)) }, width = 620.dp) { focus ->
        val list = servers
        when {
            message != null -> {
                Text(message!!, color = Color.White)
                DialogButton("OK", Modifier.focusRequesterIf(focus, true)) { onDone(Plex.isConnected(context)) }
            }
            list != null -> {
                Text(if (list.isEmpty()) "Signed in, but no Plex servers were found on this account." else "Signed in. Choose your server:", color = Color.White)
                list.forEachIndexed { i, s ->
                    DialogButton(s.name, Modifier.focusRequesterIf(focus, i == 0)) {
                        if (working) return@DialogButton
                        working = true
                        Thread {
                            val ok = Plex.choose(context, s)
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                working = false
                                if (ok) onDone(true) else message = "Couldn't reach ${s.name}. Make sure it's on and Plex Media Server is running."
                            }
                        }.start()
                    }
                }
                if (working) Text("Connecting…", color = QuietText)
            }
            else -> {
                Text("On your phone or computer, go to", color = QuietText)
                Text("plex.tv/link", style = MaterialTheme.typography.headlineMedium, color = Color.White)
                Text("and enter this code:", color = QuietText)
                Text(code ?: "…", style = MaterialTheme.typography.displayMedium, color = Accent)
                Text("This screen continues by itself once you've entered it.", color = QuietText)
                DialogButton("Cancel", Modifier.focusRequesterIf(focus, true)) { onDone(false) }
            }
        }
    }
}

/**
 * Rows from the Plex server for one kind of library ("movie", "show" or "artist"):
 * On deck, then Recently added and everything, for each matching library.
 */
@Composable
fun PlexRows(kind: String, refreshKey: Int) {
    val context = LocalContext.current
    var open by remember { mutableStateOf<PlexItem?>(null) }
    val data by produceState<Pair<List<PlexItem>, List<Pair<PlexSection, Pair<List<PlexItem>, List<PlexItem>>>>>?>(null, kind, refreshKey) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val sections = Plex.sections(context).filter { it.type == kind }
                val deck = if (kind == "artist") emptyList() else Plex.onDeck(context).filter { (kind == "movie" && it.type == "movie") || (kind == "show" && it.type == "episode") }
                deck to sections.map { s -> s to (Plex.recentlyAdded(context, s.key) to Plex.all(context, s.key)) }
            }.getOrNull()
        }
    }
    val d = data
    if (d == null) { Text("Loading from ${Plex.serverName(context) ?: "Plex"}…", color = QuietText); return }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (d.first.isNotEmpty()) PlexRow("Continue watching on Plex", d.first) { open = it }
        d.second.forEach { (section, lists) ->
            val (recent, all) = lists
            if (recent.isNotEmpty()) PlexRow("Recently added · ${section.title}", recent) { open = it }
            if (all.isNotEmpty()) PlexRow("${section.title} · ${all.size}", all) { open = it }
        }
        if (d.first.isEmpty() && d.second.isEmpty()) Text("No ${if (kind == "show") "TV" else if (kind == "artist") "music" else "movie"} libraries on ${Plex.serverName(context)}.", color = QuietText)
    }
    open?.let { item -> PlexOpen(item) { open = null } }
}

/** Plex "Continue watching" for Home. */
@Composable
fun PlexHomeRow(refreshKey: Int) {
    val context = LocalContext.current
    if (!Plex.isConnected(context)) return
    var open by remember { mutableStateOf<PlexItem?>(null) }
    val deck by produceState(emptyList<PlexItem>(), refreshKey) { value = withContext(Dispatchers.IO) { runCatching { Plex.onDeck(context) }.getOrDefault(emptyList()) } }
    if (deck.isNotEmpty()) PlexRow("Continue watching on Plex", deck) { open = it }
    open?.let { item -> PlexOpen(item) { open = null } }
}

@Composable
fun PlexRow(title: String, items: List<PlexItem>, onOpen: (PlexItem) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp).height(1.dp).background(Color(0x33FFFFFF)))
        Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(end = 40.dp)) {
            items(items, key = { it.ratingKey }) { item -> PlexTile(item) { onOpen(item) } }
        }
    }
}

@Composable
private fun PlexTile(item: PlexItem, onClick: () -> Unit) {
    val context = LocalContext.current
    val square = item.type in setOf("artist", "album", "track")
    val w: Dp = if (square) 150.dp else 130.dp
    val h: Dp = if (square) 150.dp else 195.dp
    val poster by produceState<ImageBitmap?>(null, item.ratingKey) {
        value = withContext(Dispatchers.IO) { Plex.image(context, item.thumb, if (square) 300 else 260, if (square) 300 else 390)?.let { FreeTv.logo(context, it) } }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.width(w)) {
        Surface(
            border = focusRing(RoundedCornerShape(8.dp)),
            glow = focusGlow(),
            onClick = onClick,
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
            colors = ClickableSurfaceDefaults.colors(containerColor = PanelColor, focusedContainerColor = PanelColor),
            modifier = Modifier.size(width = w, height = h),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
                val p = poster
                if (p != null) Image(p, item.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Text(item.title, color = Color.White, textAlign = TextAlign.Center, maxLines = 4, modifier = Modifier.align(Alignment.Center).padding(8.dp))
                // Progress bar for things partly watched.
                if (item.viewOffsetMs > 0 && item.durationMs > 0) {
                    Box(Modifier.fillMaxWidth().height(4.dp).background(Color(0x66000000))) {
                        Box(Modifier.fillMaxWidth(item.viewOffsetMs.toFloat() / item.durationMs).height(4.dp).background(Accent))
                    }
                }
            }
        }
        Text(item.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
        Text(item.subtitle, color = QuietText, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
    }
}

/** Opens a Plex item the right way: shows and artists browse, movies and episodes get a details page, albums play. */
@Composable
fun PlexOpen(item: PlexItem, onClose: () -> Unit) {
    when (item.type) {
        "show", "season", "artist" -> PlexBrowse(item, onClose)
        "album" -> {
            val context = LocalContext.current
            LaunchedEffect(item.ratingKey) {
                val tracks = withContext(Dispatchers.IO) { runCatching { Plex.children(context, item.ratingKey) }.getOrDefault(emptyList()) }
                val list = tracks.mapNotNull { t -> Plex.directUrl(context, t)?.let { Track(t.title, it, item.title) } }
                if (list.isNotEmpty()) MusicPlayerActivity.start(context, list)
                onClose()
            }
        }
        else -> PlexDetails(item, onClose)
    }
}

/** A show's seasons and episodes, or an artist's albums, full screen. */
@Composable
private fun PlexBrowse(parent: PlexItem, onClose: () -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf<PlexItem?>(null) }
    val kids by produceState<List<PlexItem>?>(null, parent.ratingKey) { value = withContext(Dispatchers.IO) { runCatching { Plex.children(context, parent.ratingKey) }.getOrDefault(emptyList()) } }
    // A show with seasons: load each season's episodes as a row.
    val seasons by produceState<List<Pair<PlexItem, List<PlexItem>>>?>(null, kids) {
        val k = kids ?: return@produceState
        value = if (parent.type == "show") withContext(Dispatchers.IO) { k.filter { it.type == "season" }.map { it to runCatching { Plex.children(context, it.ratingKey) }.getOrDefault(emptyList()) } } else emptyList()
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(horizontal = 64.dp, vertical = 40.dp),
            modifier = Modifier.fillMaxSize().background(Color(0xF7101418)),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(parent.title, style = MaterialTheme.typography.displaySmall, color = Color.White)
                        parent.summary?.let { Text(it, color = QuietText, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    }
                    DialogButton("Back", Modifier.width(140.dp)) { onClose() }
                }
            }
            val s = seasons
            when {
                kids == null -> item { Text("Loading…", color = QuietText) }
                parent.type == "show" && s != null -> s.forEach { (season, eps) ->
                    item(key = season.ratingKey) { PlexRow(season.title, eps) { open = it } }
                }
                else -> item { PlexRow(if (parent.type == "artist") "Albums" else "Episodes", kids!!) { open = it } }
            }
        }
    }
    open?.let { item -> PlexOpen(item) { open = null } }
}

/** A movie or episode: poster, details, Play / Resume / Start over. */
@Composable
private fun PlexDetails(item: PlexItem, onClose: () -> Unit) {
    val context = LocalContext.current
    val poster by produceState<ImageBitmap?>(null, item.ratingKey) {
        value = withContext(Dispatchers.IO) { Plex.image(context, item.thumb, 400, 600)?.let { FreeTv.logo(context, it) } }
    }
    val play = remember { FocusRequester() }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(36.dp),
            modifier = Modifier.fillMaxSize().background(Color(0xF7101418)).padding(horizontal = 64.dp, vertical = 48.dp),
        ) {
            Box(Modifier.size(width = 280.dp, height = 420.dp).background(PanelColor, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                poster?.let { Image(it, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) } ?: Text(item.title, color = Color.White)
            }
            Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                item.grandparentTitle?.let { Text(it, color = QuietText, style = MaterialTheme.typography.titleMedium) }
                Text(item.title, style = MaterialTheme.typography.displaySmall, color = Color.White)
                Text(listOfNotNull(item.subtitle.takeIf { item.type == "episode" }, item.year, if (item.durationMs > 0) "${item.durationMs / 60_000} min" else null, if (item.watched) "Watched" else null).joinToString("  ·  "),
                    color = Accent, style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (item.viewOffsetMs > 0) {
                        DialogButton("Resume (${item.viewOffsetMs / 60_000} min in)", Modifier.width(260.dp).focusRequesterIf(play, true)) { onClose(); VideoPlayerActivity.startPlex(context, item) }
                        DialogButton("Start over", Modifier.width(180.dp)) { onClose(); VideoPlayerActivity.startPlex(context, item, fromStart = true) }
                    } else {
                        DialogButton("Play", Modifier.width(200.dp).focusRequesterIf(play, true)) { onClose(); VideoPlayerActivity.startPlex(context, item) }
                    }
                    DialogButton("Back", Modifier.width(140.dp)) { onClose() }
                }
                Text(item.summary ?: "", color = Color.White, maxLines = 14, overflow = TextOverflow.Ellipsis)
                Text("From ${Plex.serverName(context) ?: "Plex"}", color = QuietText, style = MaterialTheme.typography.labelMedium)
            }
        }
        LaunchedEffect(Unit) { runCatching { play.requestFocus() } }
    }
}

/** The Shows tab: Plex TV libraries (and, later, shows from shares and USB). */
@Composable
fun ShowsTab(refreshKey: Int) {
    val context = LocalContext.current
    var connecting by remember { mutableStateOf(false) }
    var version by remember { mutableStateOf(0) }
    val shares = remember(refreshKey, version) { MusicFiles.shares(context) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(bottom = 48.dp), modifier = Modifier.fillMaxSize()) {
        item(key = "local$version") { LocalShowRows("On USB and this TV", refreshKey + version) { Shows.local(context) } }
        shares.forEach { sh -> item(key = "sh_${sh.host}_${sh.share}_${sh.path}_$version") { LocalShowRows("${sh.name} (network)", refreshKey + version) { Shows.fromShare(context, sh) } } }
        if (!Plex.isConnected(context)) {
            item {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth().background(PanelColor, RoundedCornerShape(16.dp)).padding(24.dp),
                ) {
                    Text("Shows from your media server", style = MaterialTheme.typography.titleLarge, color = Color.White)
                    Text("Shows on USB drives, in a TV Shows folder or on your network shares (added in Movies or Music setup) appear here automatically when their files are named like \"Show S01E02\". Connect Plex to add your server's shows too.", color = QuietText)
                    DialogButton("Connect Plex", Modifier.width(220.dp)) { connecting = true }
                }
            }
        } else {
            item(key = "plex$version") { PlexRows("show", refreshKey + version) }
        }
    }
    if (connecting) PlexConnectDialog { connecting = false; version++ }
}
