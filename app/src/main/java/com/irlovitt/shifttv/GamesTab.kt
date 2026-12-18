@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Games tab: reads games from USB and plays them inside Shift. The emulator for each console
 * downloads itself the first time one of its games is played. RetroArch is optional (PSP for now).
 */
@Composable
fun GamesTab(refreshKey: Int) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("shifttv", Context.MODE_PRIVATE) }
    val retroArch = remember(refreshKey) { GameLibrary.retroArch(context) }
    var access by remember(refreshKey) { mutableStateOf(GameLibrary.hasAnyAccess(context)) }
    var rescan by remember { mutableIntStateOf(0) }
    val games by produceState<List<Game>?>(initialValue = null, access, rescan, refreshKey) {
        value = if (access) withContext(Dispatchers.IO) { runCatching { GameLibrary.scan(context) }.getOrDefault(emptyList()) } else emptyList()
    }
    var recent by remember { mutableStateOf(prefs.getString("recent_games", "").orEmpty().split('\n').filter { it.isNotBlank() }) }
    var message by remember { mutableStateOf<String?>(null) }
    var emulatorsOpen by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var settingUp by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<Game?>(null) }
    var tileSize by remember { mutableStateOf(prefs.getString("game_tile_size", "Medium") ?: "Medium") }
    val tileHeight = when (tileSize) { "Small" -> 130.dp; "Large" -> 240.dp; else -> 180.dp }
    val androidGames by produceState(initialValue = emptyList<TvApp>(), refreshKey) {
        value = withContext(Dispatchers.IO) { runCatching { androidGames(context) }.getOrDefault(emptyList()) }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            access = GameLibrary.hasAnyAccess(context)
            rescan++
        }
    }
    fun pickDrive() {
        if (runCatching { picker.launch(GameLibrary.pickDriveIntent(context)) }.isFailure) {
            message = "This Fire TV doesn't include Android's folder picker. Use the adb command shown instead."
        }
    }

    fun play(game: Game) {
        if (CustomEmulators.needsInstall(context, game.console)) {
            // Consoles Shift can't run built in get their free emulator app installed automatically.
            val app = CustomEmulators.defaults.getValue(game.console)
            message = "Installing ${app.name} for ${game.console.label}\u2026"
            scope.launch {
                val ok = withContext(Dispatchers.IO) { CustomEmulators.installDefault(context, game.console) { p -> scope.launch { message = "Installing ${app.name} for ${game.console.label}\u2026 $p%" } } }
                if (!ok) { message = "Couldn't download ${app.name}. Check the internet connection and try again."; return@launch }
                // Silent installs finish in a few seconds; otherwise Android asks first.
                repeat(30) {
                    kotlinx.coroutines.delay(1_000)
                    if (CustomEmulators.get(context, game.console) != null) {
                        message = "${app.name} is ready. It's still experimental and needs a powerful TV, so some games may run slowly."
                        play(game); return@launch
                    }
                }
                message = "Once ${app.name} finishes installing, choose the game again."
            }
            return
        }
        when {
            CustomEmulators.usesRetroArch(context, game.console) && retroArch != null -> if (!GameLibrary.launch(context, game)) { message = "Couldn't start RetroArch."; return }
            CustomEmulators.get(context, game.console) != null -> if (!CustomEmulators.launch(context, game)) { message = "Couldn't start the emulator app for ${game.console.label}."; return }
            Cores.builtIn(game.console) -> GameActivity.start(context, game)
            retroArch != null -> if (!GameLibrary.launch(context, game)) { message = "Couldn't start RetroArch."; return }
            game.console.core.isEmpty() -> { message = "${game.console.label} needs an emulator app. Open Emulators \u2192 Add an emulator app."; return }
            else -> { message = "${game.console.label} games aren't built into Shift TV yet. For now they need RetroArch installed."; return }
        }
        recent = (listOf(game.path) + recent.filter { it != game.path }).take(12)
        prefs.edit().putString("recent_games", recent.joinToString("\n")).apply()
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxSize()) {
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButton("Rescan USB", Modifier.width(180.dp)) { rescan++ }
            DialogButton("Emulators", Modifier.width(170.dp)) { emulatorsOpen = true }
            DialogButton("Tile size: $tileSize", Modifier.width(220.dp)) {
                tileSize = when (tileSize) { "Small" -> "Medium"; "Medium" -> "Large"; else -> "Small" }
                prefs.edit().putString("game_tile_size", tileSize).apply()
            }
            if (access) DialogButton("Add a drive", Modifier.width(180.dp)) { pickDrive() }
            if (retroArch != null) DialogButton("Open RetroArch", Modifier.width(200.dp)) { GameLibrary.openRetroArch(context) }
        }

        val list = games
        when {
            !access -> SetupCard(
                "Let Shift TV read your USB stick",
                "Fire TV hides this permission, so Shift TV turns it on itself through the TV's ADB debugging (the same setting your computer used). " +
                    "Choose Set up with one press, then OK on the box that appears.",
                "Set up with one press",
                secondLabel = "Check again",
                onSecond = { access = GameLibrary.hasAnyAccess(context); if (access) rescan++ else message = "Not allowed yet." },
            ) { settingUp = true }
            list == null -> Text("Looking for games…", color = QuietText)
            list.isEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                SetupCard(
                    "No games found",
                    "Put games on a USB stick in one folder per console, named like nes, snes, n64, gb, gbc, gba, genesis, ps1 or arcade. Plug it into the TV and choose Rescan USB. Each console's emulator downloads itself the first time you play.",
                    "Rescan USB",
                ) { rescan++ }
                PcGamesRow()
                AndroidGamesRow(androidGames)
            }
            else -> {
                val byPath = list.associateBy { it.path }
                val recentGames = recent.mapNotNull { byPath[it] }
                // Each row scrolls to the top when it's chosen, so no row is left half-hidden above it.
                val listState = androidx.compose.foundation.lazy.rememberLazyListState()
                LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(18.dp), contentPadding = PaddingValues(bottom = 400.dp)) {
                    if (recentGames.isNotEmpty()) item(key = "recent") { Box(Modifier.snapRowOnFocus(listState, "recent")) { GameRow("Recently played", recentGames, tileHeight, first = true) { details = it } } }
                    list.groupBy { it.console }.toSortedMap(compareBy { it.ordinal }).forEach { (console, consoleGames) ->
                        item(key = console.name) { Box(Modifier.snapRowOnFocus(listState, console.name)) { GameRow("${console.label}  \u00b7  ${consoleGames.size} game${if (consoleGames.size == 1) "" else "s"}", consoleGames.sortedBy { GameLibrary.cleanTitle(it.title).lowercase() }, tileHeight, first = recentGames.isEmpty() && console == list.minOf { it.console }) { details = it } } }
                    }
                    item(key = "pc") { Box(Modifier.snapRowOnFocus(listState, "pc")) { PcGamesRow() } }
                    item(key = "android") { Box(Modifier.snapRowOnFocus(listState, "android")) { AndroidGamesRow(androidGames) } }
                }
            }
        }
    }

    details?.let { game -> GameDetails(game, onPlay = { details = null; play(game) }, onClose = { details = null }) }
    if (settingUp) OnePressSetupDialog { ok ->
        settingUp = false
        access = GameLibrary.hasAnyAccess(context)
        if (ok && access) rescan++
    }
    if (emulatorsOpen) EmulatorsDialog(retroArch) { emulatorsOpen = false }
    message?.let { text ->
        ShiftDialog(title = "Games", onDismiss = { message = null }) { focus ->
            Text(text, color = Color.White)
            DialogButton("OK", Modifier.focusRequesterIf(focus, true)) { message = null }
        }
    }
}

@Composable
private fun SetupCard(
    title: String,
    body: String,
    button: String,
    secondLabel: String? = null,
    onSecond: () -> Unit = {},
    onClick: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth().background(PanelColor, RoundedCornerShape(16.dp)).padding(24.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White)
        Text(body, color = QuietText)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButton(button, Modifier.width(240.dp), onClick)
            if (secondLabel != null) DialogButton(secondLabel, Modifier.width(200.dp), onSecond)
        }
    }
}

@Composable
private fun GameRow(title: String, games: List<Game>, tileHeight: androidx.compose.ui.unit.Dp, first: Boolean = false, onPlay: (Game) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!first) RowDivider()
        Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 40.dp)) {
            items(games, key = { it.path }) { game -> GameTile(game, tileHeight) { onPlay(game) } }
        }
    }
}

@Composable
private fun GameTile(game: Game, artHeight: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    val context = LocalContext.current
    val art by produceState<ImageBitmap?>(initialValue = null, game.path) {
        value = withContext(Dispatchers.IO) { GameMeta.boxArt(context, game, maxPx = 360) }
    }
    // Each console's box has its own shape (SNES is wide, NES and Genesis are tall);
    // size the tile to it, or to the art itself, and never crop.
    val image = art
    val aspect = image?.let { (it.width.toFloat() / it.height).coerceIn(0.55f, 1.6f) } ?: boxAspect(game.console)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.width(artHeight * aspect)) {
        Surface(
            border = focusRing(RoundedCornerShape(8.dp)),
            glow = focusGlow(),
            onClick = onClick,
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
            colors = ClickableSurfaceDefaults.colors(containerColor = PanelColor, focusedContainerColor = PanelColor),
            modifier = Modifier.size(width = artHeight * aspect, height = artHeight),
        ) {
            if (image != null) {
                Image(image, contentDescription = GameLibrary.cleanTitle(game.title), contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            } else {
                Column(
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxSize().padding(10.dp),
                ) {
                    Text(game.console.label, color = Accent, style = MaterialTheme.typography.labelMedium)
                    Text(
                        GameLibrary.cleanTitle(game.title),
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
        Text(
            GameLibrary.cleanTitle(game.title),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** Width ÷ height of each console's (North American) box. */
private fun boxAspect(c: Console) = when (c) {
    Console.SNES, Console.N64 -> 1.38f
    Console.GB, Console.GBC, Console.GBA, Console.PS1 -> 1.0f
    Console.PSP -> 0.58f
    else -> 0.72f
}

/** Lists downloaded emulators so they can be removed; saves are kept. */
@Composable
private fun EmulatorsDialog(retroArch: String?, onClose: () -> Unit) {
    val context = LocalContext.current
    var reload by remember { mutableIntStateOf(0) }
    val installed = remember(reload) { Cores.installed(context) }
    var confirm by remember { mutableStateOf<List<Console>?>(null) }
    var addingFor by remember { mutableStateOf<String?>(null) }
    var pickedConsole by remember { mutableStateOf<Console?>(null) }
    if (addingFor == "manage") pickedConsole?.let { console ->
        ShiftDialog(title = "${console.label} emulator", onDismiss = { addingFor = null }, width = 640.dp) { f ->
            Text("Now: ${CustomEmulators.describe(context, console)}", color = QuietText)
            var first = true
            if (Cores.builtIn(console)) { DialogButton("Use Shift TV's built-in emulator", Modifier.focusRequesterIf(f, first)) { CustomEmulators.set(context, console, null); reload++; addingFor = null }; first = false }
            if (console.core.isNotEmpty()) DialogButton(if (retroArch != null) "Use RetroArch" else "Use RetroArch (install it from Add games first)", Modifier.focusRequesterIf(f, first)) {
                if (retroArch != null) { CustomEmulators.set(context, console, CustomEmulators.RETROARCH); reload++; addingFor = null }
            }
            DialogButton("Use another emulator app\u2026", Modifier.focusRequesterIf(f, first && console.core.isEmpty())) { addingFor = "app" }
            if (!Cores.builtIn(console) && CustomEmulators.custom(context, console) != null) DialogButton("Go back to ${CustomEmulators.defaults[console]?.name ?: "the default"}") { CustomEmulators.set(context, console, null); reload++; addingFor = null }
            val opts = EmulatorSettings.options(console)
            if (opts.isNotEmpty()) {
                Text("Built-in emulator settings", color = Accent, style = MaterialTheme.typography.labelLarge)
                opts.forEach { o ->
                    val now = EmulatorSettings.get(context, console, o.key) ?: o.choices.first().first
                    val idx = o.choices.indexOfFirst { it.first == now }.coerceAtLeast(0)
                    DialogButton("${o.label}: ${o.choices[idx].second}") {
                        val next = o.choices[(idx + 1) % o.choices.size]
                        EmulatorSettings.set(context, console, o.key, if (next == o.choices.first()) null else next.first); reload++
                    }
                    Text(o.help, color = QuietText, style = MaterialTheme.typography.labelSmall)
                }
                Text("Changes apply the next time a game starts.", color = QuietText, style = MaterialTheme.typography.labelSmall)
                DialogButton("Reset to Shift TV's settings") { opts.forEach { EmulatorSettings.set(context, console, it.key, null) }; reload++ }
            }
            DialogButton("Done") { addingFor = null }
        }
    }
    if (addingFor == "app") {
        val apps = remember { CustomEmulators.apps(context) }
        ShiftDialog(title = "Emulator app for ${pickedConsole?.label}", onDismiss = { addingFor = null }, width = 560.dp) { f ->
            Text("Install the emulator first (from the Apps tab's store or a download), then choose it here.", color = QuietText)
            apps.forEachIndexed { i, a ->
                DialogButton(a.second, Modifier.focusRequesterIf(f, i == 0)) { pickedConsole?.let { CustomEmulators.set(context, it, a.first) }; addingFor = null; reload++ }
            }
        }
    }
    ShiftDialog(title = "Emulators", onDismiss = onClose, width = 620.dp) { focus ->
        Text(
            if (installed.isEmpty()) "No emulators downloaded yet. Each one downloads itself the first time you play that console."
            else "Choose one to remove it. Your saves are kept, and it downloads again if you play that console later.",
            color = QuietText,
        )
        installed.forEachIndexed { i, (consoles, bytes) ->
            DialogButton("${consoles.joinToString(", ") { it.label }}  \u00b7  ${formatBytes(bytes)}", Modifier.focusRequesterIf(focus, i == 0)) {
                confirm = consoles
            }
        }
        Text("Emulator for each console", color = Accent, style = MaterialTheme.typography.labelLarge)
        Text("Choose what plays each console: Shift TV's built-in emulator (with its settings), RetroArch, or another emulator app you've installed. PlayStation 2 uses Play!, installed automatically the first time.", color = QuietText)
        Console.entries.forEach { console ->
            DialogButton("${console.label}: ${CustomEmulators.describe(context, console)}") { pickedConsole = console; addingFor = "manage" }
        }
        if (retroArch != null) {
            DialogButton("Uninstall RetroArch", Modifier.focusRequesterIf(focus, installed.isEmpty())) {
                runCatching {
                    context.startActivity(
                        android.content.Intent(android.content.Intent.ACTION_DELETE, android.net.Uri.parse("package:$retroArch"))
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
        }
        DialogButton("Close", Modifier.focusRequesterIf(focus, installed.isEmpty() && retroArch == null)) { onClose() }
    }
    confirm?.let { consoles ->
        val name = consoles.joinToString(", ") { it.label }
        ShiftDialog(title = "Remove the $name emulator?", onDismiss = { confirm = null }) { focus ->
            Text("Saves stay. It downloads again the next time you play.", color = QuietText)
            DialogButton("Remove", Modifier.focusRequesterIf(focus, true)) {
                Cores.remove(context, consoles.first())
                confirm = null
                reload++
            }
            DialogButton("Cancel") { confirm = null }
        }
    }
}

/** A game's page: box art, name, console and year, description, and Play. */
@Composable
private fun GameDetails(game: Game, onPlay: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val info by produceState<GameInfo?>(initialValue = null, game.path) {
        value = withContext(Dispatchers.IO) { runCatching { GameMeta.info(context, game) }.getOrNull() }
    }
    val art by produceState<ImageBitmap?>(initialValue = null, game.path) {
        value = withContext(Dispatchers.IO) { GameMeta.boxArt(context, game, maxPx = 700) }
    }
    val play = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(36.dp),
            modifier = Modifier.fillMaxSize().background(Color(0xF7101418)).padding(horizontal = 64.dp, vertical = 48.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(width = 300.dp, height = 400.dp).background(PanelColor, RoundedCornerShape(14.dp)),
            ) {
                val image = art
                if (image != null) Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(8.dp))
                else Text(game.console.label, color = Accent)
            }
            Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
                Text(info?.name ?: GameLibrary.cleanTitle(game.title), style = MaterialTheme.typography.displaySmall, color = Color.White)
                Text(listOfNotNull(game.console.label, info?.year).joinToString("  \u00b7  "), color = Accent, style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DialogButton("Play", Modifier.width(200.dp).focusRequesterIf(play, true), onPlay)
                    DialogButton("Back", Modifier.width(160.dp), onClose)
                }
                Text(
                    when {
                        info == null -> "Looking up this game\u2026"
                        info?.description != null -> info!!.description!!
                        else -> "No description found for this game."
                    },
                    color = Color.White,
                    maxLines = 12,
                    overflow = TextOverflow.Ellipsis,
                )
                if (info?.description != null) Text("Description from Wikipedia (CC BY-SA 4.0)", color = QuietText, style = MaterialTheme.typography.labelMedium)
                Text(GameLibrary.cleanTitle(game.title).let { if (it != game.title) game.title else it }, color = QuietText, style = MaterialTheme.typography.labelMedium)
            }
        }
        LaunchedEffect(Unit) { runCatching { play.requestFocus() } }
    }
}

/** Android games installed on the TV: apps that declare themselves games, plus Amazon Luna. */
private fun androidGames(context: Context): List<TvApp> {
    val pm = context.packageManager
    return InstalledApps.load(context).filter { app ->
        if (app.packageName == "com.amazon.spiral" || app.packageName.startsWith("com.retroarch")) return@filter app.packageName == "com.amazon.spiral"
        val info = runCatching { pm.getApplicationInfo(app.packageName, 0) }.getOrNull() ?: return@filter false
        @Suppress("DEPRECATION")
        info.category == android.content.pm.ApplicationInfo.CATEGORY_GAME || info.flags and android.content.pm.ApplicationInfo.FLAG_IS_GAME != 0
    }
}

/** Opens the Amazon Appstore app itself (its search links don't work on every Fire TV). */
private fun openAppstore(context: Context) {
    if (!InstalledApps.launch(context, "com.amazon.venezia")) openAppstoreSearch(context, "games")
}

@Composable
private fun AndroidGamesRow(games: List<TvApp>) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RowDivider()
        Text("Android and cloud games", style = MaterialTheme.typography.titleMedium, color = Color.White)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 40.dp)) {
            items(games, key = { it.packageName }) { app ->
                AppGameTile(app.label, app.art) { InstalledApps.launch(context, app.packageName) }
            }
            item(key = "more") { AppGameTile("+  Get more games", null) { openAppstore(context) } }
        }
        if (games.isEmpty()) Text("Games you install from the Appstore show up here. Amazon Luna streams games with no download.", color = QuietText)
    }
}

@Composable
private fun AppGameTile(label: String, art: ImageBitmap?, onClick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.width(240.dp)) {
        Surface(
            border = focusRing(RoundedCornerShape(8.dp)),
            glow = focusGlow(),
            onClick = onClick,
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
            colors = ClickableSurfaceDefaults.colors(containerColor = PanelColor, focusedContainerColor = PanelColor),
            modifier = Modifier.size(width = 240.dp, height = 135.dp),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                if (art != null) Image(art, contentDescription = label, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                else Text(label, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(12.dp))
            }
        }
        if (art != null) Text(label, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
    }
}

/** A thin line between rows. */
@Composable
private fun RowDivider() {
    Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp).height(1.dp).background(Color(0x33FFFFFF)))
}
