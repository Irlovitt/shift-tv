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
import androidx.compose.runtime.key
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
import kotlinx.coroutines.launch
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
fun PlexRows(kind: String, refreshKey: Int, server: MediaServer = Plex) {
    val context = LocalContext.current
    var open by remember { mutableStateOf<PlexItem?>(null) }
    val data by produceState<Pair<List<PlexItem>, List<Pair<PlexSection, Pair<List<PlexItem>, List<PlexItem>>>>>?>(null, kind, refreshKey, server.id) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val sections = server.sections(context).filter { it.type == kind }
                val deck = if (kind == "artist") emptyList() else server.onDeck(context).filter { (kind == "movie" && it.type == "movie") || (kind == "show" && it.type == "episode") }
                deck to sections.map { s -> s to (server.recentlyAdded(context, s.key) to server.all(context, s.key)) }
            }.getOrNull()
        }
    }
    val d = data
    if (d == null) { Text("Loading from ${server.serverName(context) ?: server.label}…", color = QuietText); return }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (d.first.isNotEmpty()) PlexRow("Continue watching on ${server.label}", d.first) { open = it }
        d.second.forEach { (section, lists) ->
            val (recent, all) = lists
            if (recent.isNotEmpty()) PlexRow("Recently added · ${section.title}", recent) { open = it }
            if (all.isNotEmpty()) PlexRow("${section.title} · ${all.size}", all) { open = it }
        }
        if (d.first.isEmpty() && d.second.isEmpty()) Text("No ${if (kind == "show") "TV" else if (kind == "artist") "music" else "movie"} libraries on ${server.serverName(context)}.", color = QuietText)
    }
    open?.let { item -> PlexOpen(item) { open = null } }
}

/** "Continue watching" from each connected server, for Home. A renamed row keeps the server's name after it. */
@Composable
fun PlexHomeRow(row: RowConfig, refreshKey: Int) {
    val context = LocalContext.current
    val servers = Servers.connected(context)
    if (servers.isEmpty()) return
    var open by remember { mutableStateOf<PlexItem?>(null) }
    val decks by produceState(emptyList<Pair<MediaServer, List<PlexItem>>>(), refreshKey) {
        value = withContext(Dispatchers.IO) { servers.map { s -> s to runCatching { s.onDeck(context) }.getOrDefault(emptyList()) } }
    }
    decks.forEach { (s, deck) ->
        val shown = if (row.maxTiles > 0) deck.take(row.maxTiles) else deck
        val title = row.title?.let { if (decks.size > 1) "$it · ${s.label}" else it } ?: "Continue watching on ${s.label}"
        if (shown.isNotEmpty()) PlexRow(title, shown) { open = it }
    }
    open?.let { item -> PlexOpen(item) { open = null } }
}

@Composable
fun PlexRow(title: String, items: List<PlexItem>, onOpen: (PlexItem) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp).height(1.dp).background(Color(0x33FFFFFF)))
        Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 40.dp)) {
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
        value = withContext(Dispatchers.IO) { Servers.of(item.server).image(context, item.thumb, if (square) 300 else 260, if (square) 300 else 390)?.let { FreeTv.logo(context, it) } }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.width(w)) {
        Surface(
            border = focusRing(RoundedCornerShape(8.dp)),
            glow = focusGlow(),
            onClick = onClick,
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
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
                val srv = Servers.of(item.server)
                val tracks = withContext(Dispatchers.IO) { runCatching { srv.children(context, item.ratingKey) }.getOrDefault(emptyList()) }
                val list = tracks.mapNotNull { t -> srv.directUrl(context, t)?.let { Track(t.title, it, item.title) } }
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
    val kids by produceState<List<PlexItem>?>(null, parent.ratingKey) { value = withContext(Dispatchers.IO) { runCatching { Servers.of(parent.server).children(context, parent.ratingKey) }.getOrDefault(emptyList()) } }
    // A show with seasons: load each season's episodes as a row.
    val seasons by produceState<List<Pair<PlexItem, List<PlexItem>>>?>(null, kids) {
        val k = kids ?: return@produceState
        value = if (parent.type == "show") withContext(Dispatchers.IO) { k.filter { it.type == "season" }.map { it to runCatching { Servers.of(parent.server).children(context, it.ratingKey) }.getOrDefault(emptyList()) } } else emptyList()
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
        value = withContext(Dispatchers.IO) { Servers.of(item.server).image(context, item.thumb, 400, 600)?.let { FreeTv.logo(context, it) } }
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
                Text("From ${Servers.of(item.server).let { it.serverName(context) ?: it.label }}", color = QuietText, style = MaterialTheme.typography.labelMedium)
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
        listOf(Servers.jellyfin, Servers.emby).filter { it.isConnected(context) }.forEach { s ->
            item(key = "${s.id}$version") { PlexRows("show", refreshKey + version, s) }
        }
    }
    if (connecting) PlexConnectDialog { connecting = false; version++ }
}

/**
 * Connect Jellyfin or Emby: finds servers on the home network (or takes a typed address), then signs
 * in with Quick Connect (Jellyfin, no password typed on the TV) or a username and password.
 */
@Composable
fun JellyfinConnectDialog(server: Jellyfin, onDone: (Boolean) -> Unit) {
    val context = LocalContext.current
    var found by remember { mutableStateOf<List<Jellyfin.Found>?>(null) }
    var base by remember { mutableStateOf<Pair<String, String>?>(null) }
    var code by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var typing by remember { mutableStateOf<String?>(null) } // "address", "user", "pass"
    var username by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(Unit) { found = withContext(Dispatchers.IO) { server.discover() } }
    fun pick(address: String) {
        working = true; message = null
        scope.launch {
            val ok = withContext(Dispatchers.IO) { server.check(context, address) }
            working = false
            if (ok == null) message = "Couldn't reach a ${server.label} server at $address." else base = ok
        }
    }
    // Quick Connect: show a code, wait for it to be approved in Jellyfin.
    LaunchedEffect(base) {
        val b = base ?: return@LaunchedEffect
        if (server.id != "jellyfin") return@LaunchedEffect
        val qc = withContext(Dispatchers.IO) { runCatching { server.quickConnectStart(context, b.first) }.getOrNull() } ?: return@LaunchedEffect
        code = qc.second
        repeat(300) {
            kotlinx.coroutines.delay(2_000)
            if (withContext(Dispatchers.IO) { runCatching { server.quickConnectCheck(context, b.first, b.second, qc.first) }.getOrDefault(false) }) { onDone(true); return@LaunchedEffect }
        }
    }
    ShiftDialog(title = "Connect ${server.label}", onDismiss = { onDone(server.isConnected(context)) }, width = 620.dp) { focus ->
        val b = base
        if (b == null) {
            Text(if (found == null) "Looking for ${server.label} on your network\u2026" else if (found!!.isEmpty()) "No ${server.label} server answered on your network. Type its address instead." else "Servers on your network:", color = QuietText)
            found.orEmpty().forEachIndexed { i, f -> DialogButton("${f.name}  (${f.address})", Modifier.focusRequesterIf(focus, i == 0)) { pick(f.address) } }
            DialogButton("Type an address", Modifier.focusRequesterIf(focus, found?.isEmpty() == true)) { typing = "address" }
            if (working) Text("Checking\u2026", color = QuietText)
        } else {
            Text("Connected to ${b.second}.", color = Color.White)
            code?.let {
                Text("In ${server.label} on your phone or computer, open your profile \u2192 Quick Connect and enter:", color = QuietText)
                Text(it, style = MaterialTheme.typography.displayMedium, color = Accent)
                Text("This screen continues by itself. Or:", color = QuietText)
            }
            DialogButton("Sign in with username and password", Modifier.focusRequesterIf(focus, true)) { typing = "user" }
        }
        message?.let { Text(it, color = Accent) }
        DialogButton("Cancel") { onDone(server.isConnected(context)) }
    }
    when (typing) {
        "address" -> NameDialog("${server.label} address (like 192.168.1.20:8096)", "", onDone = { t -> typing = null; if (t.isNotBlank()) pick(t) }, onDismiss = { typing = null }, maxLength = 200)
        "user" -> NameDialog("Username", username, onDone = { t -> username = t.trim(); typing = "pass" }, onDismiss = { typing = null }, maxLength = 100)
        "pass" -> NameDialog("Password", "", onDone = { pw ->
            typing = null
            val b = base ?: return@NameDialog
            scope.launch {
                val ok = withContext(Dispatchers.IO) { server.signIn(context, b.first, b.second, username, pw) }
                if (ok) onDone(true) else message = "That username and password didn't work."
            }
        }, onDismiss = { typing = null }, maxLength = 200, secret = true)
    }
}

/** Connect buttons for Jellyfin, Emby (and Navidrome/Subsonic for music), with disconnect once connected. */
@Composable
fun OtherServerButtons(music: Boolean, onChanged: () -> Unit) {
    val context = LocalContext.current
    var connecting by remember { mutableStateOf<MediaServer?>(null) }
    var tick by remember { mutableStateOf(0) }
    val list = listOf<MediaServer>(Servers.jellyfin, Servers.emby) + if (music) listOf(Subsonic) else emptyList()
    key(tick) {
        list.forEach { s ->
            val name = if (s == Subsonic) "Navidrome / Subsonic" else s.label
            if (s.isConnected(context)) DialogButton("$name: connected to ${s.serverName(context)} \u2014 disconnect") { s.disconnect(context); tick++; onChanged() }
            else DialogButton("$name: connect") { connecting = s }
        }
    }
    when (val s = connecting) {
        is Jellyfin -> JellyfinConnectDialog(s) { connecting = null; tick++; onChanged() }
        Subsonic -> SubsonicConnectDialog { connecting = null; tick++; onChanged() }
        else -> {}
    }
}

@Composable
private fun SubsonicConnectDialog(onDone: () -> Unit) {
    val context = LocalContext.current
    var step by remember { mutableStateOf("address") }
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    when (step) {
        "address" -> NameDialog("Navidrome / Subsonic address (like 192.168.1.20:4533)", address, onDone = { address = it.trim(); step = "user" }, onDismiss = onDone, maxLength = 200)
        "user" -> NameDialog("Username", user, onDone = { user = it.trim(); step = "pass" }, onDismiss = onDone, maxLength = 100)
        "pass" -> NameDialog("Password", "", onDone = { pw ->
            step = "working"
            scope.launch {
                val ok = withContext(Dispatchers.IO) { Subsonic.signIn(context, address, user, pw) }
                if (ok) onDone() else { message = "Couldn't sign in to $address with that username and password."; step = "error" }
            }
        }, onDismiss = onDone, maxLength = 200, secret = true)
        "working" -> ShiftDialog("Navidrome / Subsonic", onDismiss = onDone) { Text("Signing in\u2026", color = QuietText) }
        else -> ShiftDialog("Navidrome / Subsonic", onDismiss = onDone) { f ->
            Text(message.orEmpty(), color = Accent)
            DialogButton("Try again", Modifier.focusRequesterIf(f, true)) { step = "address" }
            DialogButton("Cancel") { onDone() }
        }
    }
}
