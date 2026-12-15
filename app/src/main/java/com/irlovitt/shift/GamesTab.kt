@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shift

import android.content.Context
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

/**
 * The Games tab: installs RetroArch if needed, reads games from USB, and launches each game
 * straight into play. RetroArch only shows up once, to download cores.
 */
@Composable
fun GamesTab(refreshKey: Int) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("shift", Context.MODE_PRIVATE) }
    val retroArch = remember(refreshKey) { GameLibrary.retroArch(context) }
    if (retroArch == null) { GamesEmpty(); return }

    var access by remember(refreshKey) { mutableStateOf(GameLibrary.hasStorageAccess(context)) }
    var rescan by remember { mutableIntStateOf(0) }
    val games by produceState<List<Game>?>(initialValue = null, access, rescan, refreshKey) {
        value = if (access) withContext(Dispatchers.IO) { runCatching { GameLibrary.scan(context) }.getOrDefault(emptyList()) } else emptyList()
    }
    var coresHelp by remember { mutableStateOf(false) }
    var coresDone by remember { mutableStateOf(prefs.getBoolean("cores_done", false)) }
    var recent by remember { mutableStateOf(prefs.getString("recent_games", "").orEmpty().split('\n').filter { it.isNotBlank() }) }
    var message by remember { mutableStateOf<String?>(null) }

    fun play(game: Game) {
        if (!GameLibrary.launch(context, game)) { message = "Couldn't start RetroArch."; return }
        recent = (listOf(game.path) + recent.filter { it != game.path }).take(12)
        prefs.edit().putString("recent_games", recent.joinToString("\n")).apply()
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxSize()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DialogButton("Rescan USB", Modifier.width(180.dp)) { rescan++ }
            DialogButton("Set up cores", Modifier.width(180.dp)) { coresHelp = true }
            DialogButton("Open RetroArch", Modifier.width(200.dp)) { GameLibrary.openRetroArch(context) }
            DialogButton("Cloud and Android games", Modifier.width(280.dp)) { openAppstoreSearch(context, "games") }
        }

        val list = games
        when {
            !access -> SetupCard(
                "Let Shift read your USB stick",
                "Fire TV's own switch for this is broken (choosing All Files just bounces back), so grant it once from your computer:\n" +
                    "adb shell appops set com.irlovitt.shift MANAGE_EXTERNAL_STORAGE allow\n" +
                    "adb shell appops set com.retroarch MANAGE_EXTERNAL_STORAGE allow\n" +
                    "Then choose Check again.",
                "Check again",
            ) { access = GameLibrary.hasStorageAccess(context); if (!access) message = "Not allowed yet. Run the commands shown, then choose Check again." }
            list == null -> Text("Looking for games…", color = QuietText)
            list.isEmpty() -> SetupCard(
                "No games found",
                "Put games on a USB stick in one folder per console, named like nes, snes, n64, gb, gbc, gba, genesis, ps1, psp or arcade. Plug it into the TV and choose Rescan USB.",
                "Rescan USB",
            ) { rescan++ }
            else -> {
                if (!coresDone) {
                    SetupCard(
                        "One-time step: add cores",
                        "RetroArch needs a small \"core\" for each console before games will start. Choose Set up cores to see exactly which ones you need.",
                        "Set up cores",
                    ) { coresHelp = true }
                }
                val byPath = list.associateBy { it.path }
                val recentGames = recent.mapNotNull { byPath[it] }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(18.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
                    if (recentGames.isNotEmpty()) item { GameRow("Recently played", recentGames, ::play) }
                    list.groupBy { it.console }.toSortedMap(compareBy { it.ordinal }).forEach { (console, consoleGames) ->
                        item(key = console.name) { GameRow("${console.label} (${consoleGames.size})", consoleGames.sortedBy { GameLibrary.cleanTitle(it.title).lowercase() }, ::play) }
                    }
                }
            }
        }
    }

    if (coresHelp) {
        val needed = games.orEmpty().map { it.console.coreName }.distinct().ifEmpty { Console.entries.map { it.coreName }.distinct() }
        ShiftDialog(title = "Set up cores (once)", onDismiss = { coresHelp = false }, width = 620.dp) { focus ->
            Text("1. Choose Open RetroArch.\n2. Go to Main Menu → Online Updater → Core Downloader.\n3. Install each of these:", color = Color.White)
            Text(needed.joinToString("\n") { "•  $it" }, color = Accent)
            Text("4. Press Home to come back to Shift. From then on, games open straight from here.", color = Color.White)
            DialogButton("Open RetroArch", Modifier.focusRequesterIf(focus, true)) { coresHelp = false; GameLibrary.openRetroArch(context) }
            DialogButton("I've installed them") {
                coresHelp = false; coresDone = true
                prefs.edit().putBoolean("cores_done", true).apply()
            }
        }
    }
    message?.let { text ->
        ShiftDialog(title = "Games", onDismiss = { message = null }) { focus ->
            Text(text, color = Color.White)
            DialogButton("OK", Modifier.focusRequesterIf(focus, true)) { message = null }
        }
    }
}

@Composable
private fun SetupCard(title: String, body: String, button: String, onClick: () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth().background(PanelColor, RoundedCornerShape(16.dp)).padding(24.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White)
        Text(body, color = QuietText)
        DialogButton(button, Modifier.width(240.dp), onClick)
    }
}

@Composable
private fun GameRow(title: String, games: List<Game>, onPlay: (Game) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(end = 40.dp)) {
            items(games, key = { it.path }) { game -> GameTile(game) { onPlay(game) } }
        }
    }
}

@Composable
private fun GameTile(game: Game, onClick: () -> Unit) {
    val context = LocalContext.current
    val art by produceState<ImageBitmap?>(initialValue = null, game.path) {
        value = withContext(Dispatchers.IO) { GameLibrary.boxArt(context, game) }
    }
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
        colors = ClickableSurfaceDefaults.colors(containerColor = PanelColor, focusedContainerColor = PanelColor),
        modifier = Modifier.size(width = 150.dp, height = 200.dp),
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            val image = art
            if (image != null) {
                Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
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
            if (image != null) {
                Text(
                    GameLibrary.cleanTitle(game.title),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.fillMaxWidth().background(Color(0xCC000000)).padding(6.dp).height(18.dp),
                )
            }
        }
    }
}
