package com.irlovitt.shift.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

val Accent = Color(0xFF4F8CFF)
val Background = Color(0xFF101418)
val Panel = Color(0xFF1B222A)
val Quiet = Color(0xFF9AA6B2)

enum class Tab(val title: String) { Home("Home"), Movies("Movies"), Music("Music"), Games("Games"), Apps("Apps"), Settings("Settings") }

/** Shift for Linux: full screen, driven by a remote, keyboard or controller (arrows, Enter, Esc). */
fun main() = application {
    val state = rememberWindowState(placement = WindowPlacement.Fullscreen)
    Window(onCloseRequest = ::exitApplication, title = "Shift", undecorated = true, state = state) {
        MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Background)) { ShiftDesktop() }
    }
}

@Composable
fun ShiftDesktop() {
    var tab by remember { mutableStateOf(Tab.Home) }
    val focus = LocalFocusManager.current
    val firstTab = remember { FocusRequester() }
    Column(
        Modifier.fillMaxSize().background(Background).padding(horizontal = 56.dp, vertical = 28.dp)
            // Remotes and keyboards: arrows move the highlight, Esc goes back to the tabs.
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionUp -> focus.moveFocus(FocusDirection.Up)
                    Key.DirectionDown -> focus.moveFocus(FocusDirection.Down)
                    Key.DirectionLeft -> focus.moveFocus(FocusDirection.Left)
                    Key.DirectionRight -> focus.moveFocus(FocusDirection.Right)
                    Key.Escape, Key.Back, Key.MoveHome -> { runCatching { firstTab.requestFocus() }; true }
                    else -> false
                }
            },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Shift", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 24.dp))
            Tab.entries.forEachIndexed { i, t ->
                Pill(t.title, selected = t == tab, modifier = if (i == 0) Modifier.focusRequester(firstTab) else Modifier, onFocus = { tab = t }) { tab = t }
            }
        }
        Spacer(Modifier.height(24.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                Tab.Home -> HomeTab()
                Tab.Movies -> MediaTab("Videos", Linux.videoExt, "movies")
                Tab.Music -> MediaTab("Music", Linux.audioExt, "music")
                Tab.Games -> GamesTab()
                Tab.Apps -> AppsTab(shiftOnly = false)
                Tab.Settings -> SettingsTab()
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { firstTab.requestFocus() } }
}

/** A focusable, clickable box with Shift's highlight: white ring, slight growth. */
@Composable
fun Tile(modifier: Modifier = Modifier, onFocus: () -> Unit = {}, onClick: () -> Unit, content: @Composable BoxScope.(Boolean) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier
            .scale(if (focused) 1.05f else 1f)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
            .onKeyEvent { e -> if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter || e.key == Key.Spacebar || e.key == Key.DirectionCenter)) { onClick(); true } else false }
            .focusable()
            .background(if (focused) Color(0xFF2B3A4E) else Panel, shape)
            .then(if (focused) Modifier.border(3.dp, Color.White, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) { content(focused) }
}

@Composable
fun Pill(label: String, selected: Boolean, modifier: Modifier = Modifier, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    Tile(modifier.height(44.dp).widthIn(min = 110.dp), onFocus = onFocus, onClick = onClick) { focused ->
        Text(label, color = if (selected || focused) Color.White else Quiet, fontSize = 18.sp, modifier = Modifier.padding(horizontal = 20.dp))
    }
}

@Composable
fun RowTitle(t: String) = Text(t, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp, bottom = 10.dp))

@Composable
fun AppRow(title: String, apps: List<LinuxApp>) {
    if (apps.isEmpty()) return
    RowTitle(title)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(12.dp)) {
        items(apps, key = { it.id }) { app ->
            Tile(Modifier.size(220.dp, 124.dp), onClick = { Linux.launch(app) }) {
                Text(app.name, color = Color.White, fontSize = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(12.dp))
            }
        }
    }
}

@Composable
fun HomeTab() {
    val apps by produceState(emptyList<LinuxApp>()) { value = withContext(Dispatchers.IO) { Linux.apps() } }
    LazyColumn {
        item { AppRow("Shift apps", apps.filter { it.shift }) }
        item { AppRow("Watch", apps.filter { a -> a.categories.any { it in setOf("AudioVideo", "Video", "Player", "TV") } }) }
        item { AppRow("Play", apps.filter { "Game" in it.categories }) }
        item { Text("Shift for Linux is an early preview. Use the arrow keys or a remote, Enter to choose, Esc to go back to the tabs.", color = Quiet, modifier = Modifier.padding(top = 24.dp)) }
    }
}

@Composable
fun MediaTab(folder: String, ext: Set<String>, kind: String) {
    val files by produceState<List<File>?>(null) { value = withContext(Dispatchers.IO) { Linux.media(folder, ext) } }
    val hasMpv = remember { Linux.has("mpv") }
    val list = files
    LazyColumn {
        if (!hasMpv) item { Text("Shift plays $kind with mpv. Install it (for example: sudo apt install mpv) and come back.", color = Accent) }
        when {
            list == null -> item { Text("Looking for $kind…", color = Quiet) }
            list.isEmpty() -> item { Text("No $kind found. Put them in your $folder folder or on a USB drive.", color = Quiet) }
            else -> list.groupBy { it.parentFile?.name ?: folder }.forEach { (dir, fs) ->
                item(key = dir) {
                    RowTitle("$dir · ${fs.size}")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(12.dp)) {
                        items(fs, key = { it.absolutePath }) { f ->
                            Tile(Modifier.size(200.dp, if (kind == "music") 120.dp else 260.dp), onClick = { Linux.play(f.absolutePath) }) {
                                Text(f.nameWithoutExtension.replace('.', ' ').replace('_', ' '), color = Color.White, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(12.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GamesTab() {
    val apps by produceState(emptyList<LinuxApp>()) { value = withContext(Dispatchers.IO) { Linux.apps() } }
    LazyColumn {
        item { AppRow("Games and launchers", apps.filter { "Game" in it.categories }) }
        item { Text("Built-in emulation (the same emulators as Shift on Fire TV) is coming to the Linux version next. Steam, RetroArch and other game apps you install show up here.", color = Quiet, modifier = Modifier.padding(top = 16.dp)) }
    }
}

@Composable
fun AppsTab(shiftOnly: Boolean) {
    val apps by produceState(emptyList<LinuxApp>()) { value = withContext(Dispatchers.IO) { Linux.apps() } }
    LazyColumn {
        item { AppRow("Shift apps", apps.filter { it.shift }) }
        if (!shiftOnly) apps.filterNot { it.shift }.chunked(6).forEachIndexed { i, chunk -> item { AppRow(if (i == 0) "All apps" else "", chunk) } }
    }
}

@Composable
fun SettingsTab() {
    var net by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { net = withContext(Dispatchers.IO) { Linux.network() } }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(net, color = Color.White, fontSize = 18.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Pill("Volume −", false) { Linux.volume("5%-") }
            Pill("Mute", false) { Linux.mute() }
            Pill("Volume +", false) { Linux.volume("5%+") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Pill("Sleep", false) { Linux.power("suspend") }
            Pill("Restart", false) { Linux.power("reboot") }
            Pill("Turn off", false) { Linux.power("poweroff") }
        }
        Text("Shift for Linux · ${Linux.hostname()} · GPLv3", color = Quiet)
    }
}
