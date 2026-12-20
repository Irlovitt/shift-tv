@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

val Accent = Color(0xFF4F8CFF)
private val Background = Color(0xFF101418)
private val TileColor = Color(0xFF1E252D)

internal enum class Section(val title: String) {
    Home("Home"), Movies("Movies"), Shows("Shows"), Music("Music"), LiveTv("Live TV"), Games("Games"), Apps("Apps")
}

@Composable
fun ShiftApp(state: ShiftState, refreshKey: Int) {
    val context = LocalContext.current
    val apps by produceState(initialValue = emptyList<TvApp>(), refreshKey) {
        value = withContext(Dispatchers.IO) { InstalledApps.load(context) }
    }

    // Checks GitHub for a newer Shift build on start and every 6 hours.
    LaunchedEffect(Unit) {
        while (true) {
            withContext(Dispatchers.IO) { Updater.check(context) }?.let { state.update = it }
            delay(6 * 60 * 60 * 1000L)
        }
    }
    val arrangement = state.arrangement
    val entries = remember(apps, arrangement) { arrange(apps, arrangement) }
    val hiddenApps = remember(apps, arrangement) { apps.filter { it.packageName in arrangement.hidden } }

    var selected by rememberSaveable { mutableIntStateOf(0) }
    // Tabs the viewer hasn't hidden in Advanced settings; Home is always there.
    val sections = Section.entries.filter { it == Section.Home || it.name !in state.hiddenTabs }
    if (selected >= sections.size) selected = 0
    var focused by remember { mutableStateOf<HomeEntry?>(null) }
    var movingId by remember { mutableStateOf<String?>(null) }
    var optionsFor by remember { mutableStateOf<HomeEntry?>(null) }
    var folderPickFor by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<Folder?>(null) }
    var openFolderId by remember { mutableStateOf<String?>(null) }
    var showHidden by remember { mutableStateOf(false) }

    val openFolder = entries.filterIsInstance<FolderEntry>().firstOrNull { it.folder.id == openFolderId }

    // As the home screen, Back never leaves Shift: it returns to the Home tab instead.
    BackHandler(enabled = true) { selected = 0 }
    androidx.compose.runtime.LaunchedEffect(state.homePressed) { if (state.homePressed > 0) selected = 0 }

    val tileActions = TileActions(
        onClick = { entry ->
            when (entry) {
                is AppEntry -> InstalledApps.launch(context, entry.app.packageName)
                is FolderEntry -> openFolderId = entry.folder.id
            }
        },
        onLongClick = { entry -> optionsFor = entry },
        onFocused = { entry -> focused = entry },
        movingId = movingId,
        onMove = { delta ->
            movingId?.let { id -> state.updateArrangement(state.arrangement.moved(entries, id, delta)) }
        },
        onMoveDone = { movingId = null },
    )

    MaterialTheme(colorScheme = darkColorScheme(primary = Accent)) {
        Box(modifier = Modifier.fillMaxSize().background(Background)) {
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = state.screenMargin.dp, vertical = (24 + (state.screenMargin - 48).coerceAtLeast(0) / 2).dp)) {
                TopBar(
                    state = state,
                    sections = sections,
                    selected = selected,
                    onSelect = { selected = it },
                )
                Spacer(Modifier.height(20.dp))
                when (sections[selected]) {
                    Section.Home -> HomeSection(state, apps, entries, focused, tileActions)
                    Section.Apps -> AppsSection(entries, hiddenApps.size, tileActions, onShowHidden = { state.guarded("Enter the PIN to show hidden apps") { showHidden = true } })
                    Section.Movies -> MoviesTab(refreshKey)
                    Section.Shows -> ShowsTab(refreshKey)
                    Section.Music -> MusicTab(refreshKey)
                    Section.LiveTv -> LiveTvTab(refreshKey)
                    Section.Games -> GamesTab(refreshKey)
                }
            }

            if (openFolder != null) {
                FolderView(
                    entry = openFolder,
                    actions = tileActions.copy(movingId = null),
                    onClose = { openFolderId = null },
                )
            }
            if (state.statsOverlay) {
                val snapshot by rememberSystemSnapshot()
                StatsOverlay(snapshot, Modifier.align(Alignment.BottomEnd).padding(24.dp))
            }
            if (state.editorOpen) {
                HomeEditor(state) { id ->
                    when {
                        id.startsWith("app:") -> apps.firstOrNull { "app:" + it.packageName == id }?.label ?: "Uninstalled app"
                        id.startsWith("folder:") -> arrangement.folders.firstOrNull { "folder:" + it.id == id }?.name ?: "Removed folder"
                        else -> id
                    }
                }
            }
            if (state.networkOpen) NetworkScreen(state)
            if (state.controllersOpen) ControllersScreen(state)
            if (state.dataOpen) DataScreen { state.dataOpen = false; state.advancedOpen = true }
            if (state.advancedOpen) AdvancedScreen(state)
            state.lastCrash?.let { crash ->
                ShiftDialog(title = "Shift TV closed unexpectedly last time", onDismiss = { state.lastCrash = null }, width = 760.dp) { focus ->
                    Text("Sorry about that. If it happens again, a photo of this screen shows what went wrong.", color = QuietText)
                    Text(crash.lines().take(14).joinToString("\n"), color = Color.White, style = MaterialTheme.typography.labelSmall)
                    DialogButton("OK", Modifier.focusRequesterIf(focus, true)) { state.lastCrash = null }
                }
            }
            if (state.panelOpen) QuickPanel(state)
            if (state.showPicker) ProfilePicker(state)
            PinPrompt(state)
        }

        optionsFor?.let { entry ->
            val close = { optionsFor = null }
            when (entry) {
                is AppEntry -> AppOptionsDialog(
                    app = entry.app,
                    pinned = state.layout.isPinned(entry.id),
                    onTogglePin = {
                        close()
                        val l = state.layout
                        state.updateLayout(if (l.isPinned(entry.id)) l.unpin(entry.id) else l.pin(entry.id))
                    },
                    inFolder = state.arrangement.folders.any { entry.app.packageName in it.packages },
                    canMove = entries.any { it.id == entry.id },
                    onMove = { close(); movingId = entry.id },
                    onAddToFolder = { close(); folderPickFor = entry.app.packageName },
                    onRemoveFromFolder = { close(); state.updateArrangement(state.arrangement.removeFromFolder(entry.app.packageName)) },
                    onHide = { close(); state.updateArrangement(state.arrangement.hide(entry.app.packageName)) },
                    onDismiss = close,
                )
                is FolderEntry -> FolderOptionsDialog(
                    folder = entry.folder,
                    pinned = state.layout.isPinned(entry.id),
                    onTogglePin = {
                        close()
                        val l = state.layout
                        state.updateLayout(if (l.isPinned(entry.id)) l.unpin(entry.id) else l.pin(entry.id))
                    },
                    onOpen = { close(); openFolderId = entry.folder.id },
                    onMove = { close(); movingId = entry.id },
                    onRename = { close(); renaming = entry.folder },
                    onDelete = { close(); openFolderId = null; state.updateArrangement(state.arrangement.deleteFolder(entry.folder.id)) },
                    onDismiss = close,
                )
            }
        }
        folderPickFor?.let { pkg ->
            ShiftDialog(title = "Add to folder", onDismiss = { folderPickFor = null }) { first ->
                DialogButton("New folder", Modifier.focusRequesterIf(first, true)) {
                    folderPickFor = null
                    state.updateArrangement(state.arrangement.addToFolder(entries, pkg, null))
                }
                state.arrangement.folders.forEach { folder ->
                    DialogButton(folder.name) {
                        folderPickFor = null
                        state.updateArrangement(state.arrangement.addToFolder(entries, pkg, folder.id))
                    }
                }
                DialogButton("Cancel") { folderPickFor = null }
            }
        }
        renaming?.let { folder ->
            NameDialog(
                title = "Rename folder",
                initial = folder.name,
                onDone = { name -> renaming = null; state.updateArrangement(state.arrangement.renameFolder(folder.id, name)) },
                onDismiss = { renaming = null },
            )
        }
        if (showHidden) {
            ShiftDialog(title = "Hidden apps", onDismiss = { showHidden = false }) { first ->
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.height(360.dp).verticalScroll(rememberScrollState()),
                ) {
                    hiddenApps.forEachIndexed { index, app ->
                        DialogButton("Show ${app.label}", Modifier.focusRequesterIf(first, index == 0)) {
                            state.updateArrangement(state.arrangement.unhide(app.packageName))
                        }
                    }
                    DialogButton("Close", Modifier.focusRequesterIf(first, hiddenApps.isEmpty())) { showHidden = false }
                }
            }
        }
    }
}

/** What a tile does when clicked, long-pressed, focused or moved. */
data class TileActions(
    val onClick: (HomeEntry) -> Unit,
    val onLongClick: (HomeEntry) -> Unit,
    val onFocused: (HomeEntry) -> Unit,
    val movingId: String?,
    val onMove: (Int) -> Unit,
    val onMoveDone: () -> Unit,
)

@Composable
private fun TopBar(state: ShiftState, sections: List<Section>, selected: Int, onSelect: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Surface(
            border = focusRing(shape = CircleShape),
            glow = focusGlow(),
            onClick = { state.showPicker = true },
            shape = ClickableSurfaceDefaults.shape(shape = CircleShape),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
        ) {
            Avatar(state.activeProfile, 40.dp)
        }
        Spacer(Modifier.width(16.dp))
        // Tabs stay inside their own space, so nothing to their right is ever drawn over.
        TabRow(selectedTabIndex = selected, modifier = Modifier.weight(1f).clipToBounds()) {
            sections.forEachIndexed { index, section ->
                Tab(selected = index == selected, onFocus = { onSelect(index) }) {
                    Text(
                        text = section.title,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        NowPlayingPill()
        Surface(
            border = focusRing(shape = CircleShape),
            glow = focusGlow(),
            onClick = { state.panelOpen = true },
            shape = ClickableSurfaceDefaults.shape(shape = CircleShape),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(40.dp).background(TileColor, CircleShape)) {
                GearIcon()
            }
        }
        state.update?.let {
            Spacer(Modifier.width(12.dp))
            Text("Update ready", color = Accent, style = MaterialTheme.typography.labelLarge)
        }
        Spacer(Modifier.width(16.dp))
        Clock()
    }
}

@Composable
private fun Clock() {
    val time by produceState(initialValue = now()) {
        while (true) {
            value = now()
            delay(15_000)
        }
    }
    Text(text = time, style = MaterialTheme.typography.titleLarge, color = Color.White)
}

private fun now(): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())

@Composable
private fun HomeSection(
    state: ShiftState,
    apps: List<TvApp>,
    entries: List<HomeEntry>,
    focused: HomeEntry?,
    actions: TileActions,
) {
    val layout = state.layout
    val arrangement = state.arrangement
    val pinned = remember(layout, apps, entries, arrangement) { resolvePinned(layout, apps, entries, arrangement) }
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        if (layout.bannerOn) {
            FeaturedBanner(state, focused)
            Spacer(Modifier.height(20.dp))
        }
        if (actions.movingId != null) {
            Text("Moving: press left or right, then OK to drop", color = QuietText)
        }
        layout.rows.filter { it.visible }.forEach { row ->
            // Media rows: each profile's own, in the place this profile put them.
            when (row.id) {
                "continue" -> { ContinueRow(row, state.activeProfileId, state.homeRefresh); return@forEach }
                "servers" -> { PlexHomeRow(row, state.homeRefresh); return@forEach }
                "recent" -> { RecentRow(row, state.homeRefresh); return@forEach }
            }
            val rowEntries = when (row.id) {
                "pinned" -> pinned
                "apps" -> entries
                else -> emptyList()
            }
            if (rowEntries.isEmpty()) return@forEach
            val shown = if (row.maxTiles > 0) rowEntries.take(row.maxTiles) else rowEntries
            val rowActions = if (row.id == "apps") actions else actions.copy(movingId = null)
            Text(row.displayTitle(), style = MaterialTheme.typography.titleLarge, color = Color.White)
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(start = 14.dp, end = 40.dp, top = 14.dp, bottom = 14.dp),
            ) {
                items(shown, key = { it.id }) { entry ->
                    EntryTile(entry, rowActions, Modifier.width(200.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** Top Shelf-style banner for whatever tile has focus. Server and USB content will fill it later. */
@Composable
private fun FeaturedBanner(state: ShiftState, entry: HomeEntry?) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(200.dp)
            .background(TileColor, RoundedCornerShape(16.dp)),
    ) {
        val app = (entry as? AppEntry)?.app
        val art = app?.art
        if (app != null && art != null) {
            Image(
                bitmap = art,
                contentDescription = null,
                contentScale = if (app.hasBanner) ContentScale.Crop else ContentScale.Fit,
                modifier = if (app.hasBanner) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier.fillMaxHeight().aspectRatio(1f).align(Alignment.CenterEnd).padding(40.dp)
                },
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.horizontalGradient(listOf(Color(0xE6101418), Color.Transparent))),
        )
        Column(modifier = Modifier.align(Alignment.CenterStart).padding(32.dp)) {
            val title = when (entry) {
                is AppEntry -> entry.app.label
                is FolderEntry -> entry.folder.name
                null -> "Hi, ${state.activeProfile.name}"
            }
            val subtitle = when (entry) {
                is AppEntry -> "Press OK to open · hold OK for options"
                is FolderEntry -> "${entry.apps.size} apps"
                null -> "Pick an app below"
            }
            Text(title, style = MaterialTheme.typography.displaySmall, color = Color.White)
            Text(subtitle, style = MaterialTheme.typography.titleMedium, color = QuietText)
        }
    }
}

@Composable
private fun AppsSection(entries: List<HomeEntry>, hiddenCount: Int, actions: TileActions, onShowHidden: () -> Unit) {
    Column {
        if (hiddenCount > 0) {
            Row {
                DialogButton("Hidden apps ($hiddenCount)", Modifier.width(240.dp), onShowHidden)
            }
            Spacer(Modifier.height(12.dp))
        }
        if (actions.movingId != null) {
            Text("Moving: press left or right, then OK to drop", color = QuietText)
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(200.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(start = 14.dp, end = 40.dp, top = 14.dp, bottom = 14.dp),
        ) {
            items(entries, key = { it.id }) { entry -> EntryTile(entry, actions) }
        }
    }
}

@Composable
private fun FolderView(entry: FolderEntry, actions: TileActions, onClose: () -> Unit) {
    BackHandler { onClose() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xF2101418))
            .padding(horizontal = 96.dp, vertical = 48.dp),
    ) {
        Column {
            Text(entry.folder.name, style = MaterialTheme.typography.displaySmall, color = Color.White)
            Spacer(Modifier.height(24.dp))
            LazyVerticalGrid(
                columns = GridCells.Adaptive(200.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(entry.apps, key = { it.packageName }) { app -> EntryTile(AppEntry(app), actions) }
            }
        }
    }
}

@Composable
private fun EntryTile(entry: HomeEntry, actions: TileActions, modifier: Modifier = Modifier) {
    val moving = actions.movingId == entry.id
    val label = when (entry) {
        is AppEntry -> entry.app.label
        is FolderEntry -> entry.folder.name
    }
    Column(modifier = modifier) {
        Surface(
            border = focusRing(shape = RoundedCornerShape(12.dp)),
            glow = focusGlow(),
            onClick = { if (!moving) actions.onClick(entry) },
            onLongClick = { if (!moving) actions.onLongClick(entry) },
            shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(12.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .then(if (moving) Modifier.border(3.dp, Accent, RoundedCornerShape(12.dp)) else Modifier)
                .onFocusChanged { if (it.isFocused) actions.onFocused(entry) else if (moving) actions.onMoveDone() }
                .onPreviewKeyEvent { event ->
                    if (!moving) return@onPreviewKeyEvent false
                    val isDown = event.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN
                    when (event.key) {
                        Key.DirectionLeft -> { if (isDown) actions.onMove(-1); true }
                        Key.DirectionRight -> { if (isDown) actions.onMove(1); true }
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Back -> {
                            if (!isDown) actions.onMoveDone(); true
                        }
                        else -> false
                    }
                },
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize().background(TileColor)) {
                when (entry) {
                    is AppEntry -> AppArt(entry.app)
                    is FolderEntry -> FolderArt(entry)
                }
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = QuietText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp, start = 4.dp),
        )
    }
}

@Composable
private fun AppArt(app: TvApp) {
    val art = app.art
    if (art != null) {
        Image(
            bitmap = art,
            contentDescription = app.label,
            contentScale = if (app.hasBanner) ContentScale.Crop else ContentScale.Fit,
            modifier = if (app.hasBanner) Modifier.fillMaxSize() else Modifier.fillMaxSize().padding(20.dp),
        )
    } else {
        Text(app.label, color = Color.White)
    }
}

/** Up to four small icons in a 2x2 grid. */
@Composable
private fun FolderArt(entry: FolderEntry) {
    val previews = entry.apps.take(4)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(10.dp)) {
        previews.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                pair.forEach { app ->
                    val art = app.art
                    Box(modifier = Modifier.size(width = 64.dp, height = 36.dp)) {
                        if (art != null) {
                            Image(bitmap = art, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppOptionsDialog(
    app: TvApp,
    pinned: Boolean,
    onTogglePin: () -> Unit,
    inFolder: Boolean,
    canMove: Boolean,
    onMove: () -> Unit,
    onAddToFolder: () -> Unit,
    onRemoveFromFolder: () -> Unit,
    onHide: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    ShiftDialog(title = app.label, onDismiss = onDismiss) { first ->
        DialogButton("Open", Modifier.focusRequesterIf(first, true)) {
            onDismiss()
            InstalledApps.launch(context, app.packageName)
        }
        DialogButton(if (pinned) "Unpin from Home" else "Pin to Home", onClick = onTogglePin)
        if (canMove) DialogButton("Move", onClick = onMove)
        DialogButton(if (inFolder) "Move to another folder" else "Add to folder", onClick = onAddToFolder)
        if (inFolder) DialogButton("Remove from folder", onClick = onRemoveFromFolder)
        DialogButton("Hide", onClick = onHide)
        DialogButton("App info") {
            onDismiss()
            startSafely(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}")))
        }
        DialogButton("Uninstall") {
            onDismiss()
            startSafely(context, Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.packageName}")))
        }
        DialogButton("Cancel", onClick = onDismiss)
    }
}

@Composable
private fun FolderOptionsDialog(
    folder: Folder,
    pinned: Boolean,
    onTogglePin: () -> Unit,
    onOpen: () -> Unit,
    onMove: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    ShiftDialog(title = folder.name, onDismiss = onDismiss) { first ->
        DialogButton("Open", Modifier.focusRequesterIf(first, true), onClick = onOpen)
        DialogButton(if (pinned) "Unpin from Home" else "Pin to Home", onClick = onTogglePin)
        DialogButton("Move", onClick = onMove)
        DialogButton("Rename", onClick = onRename)
        DialogButton("Remove folder (apps go back to Home)", onClick = onDelete)
        DialogButton("Cancel", onClick = onDismiss)
    }
}

@Composable
private fun Placeholder(message: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(message, style = MaterialTheme.typography.titleMedium, color = QuietText)
    }
}

private fun startSafely(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/**
 * While music plays: a round button beside the gear. Highlighting it widens it to show the
 * station and song; pressing it opens the player.
 */
@Composable
private fun NowPlayingPill() {
    val context = LocalContext.current
    if (NowPlaying.kind == null) return
    var focused by remember { mutableStateOf(false) }
    val width by androidx.compose.animation.core.animateDpAsState(if (focused) 280.dp else 40.dp, label = "pill")
    Surface(
        border = focusRing(RoundedCornerShape(20.dp)),
        glow = focusGlow(),
        onClick = { NowPlaying.open(context) },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(20.dp)),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color(0xFF2A2340), focusedContainerColor = Color(0xFF3A2F5C)),
        modifier = Modifier.padding(end = 12.dp).width(width).height(40.dp).onFocusChanged { focused = it.isFocused },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            Text(if (NowPlaying.isPlaying) "\u266B" else "\u23F8", color = Accent)
            if (focused) {
                Column(Modifier.padding(start = 10.dp)) {
                    Text(NowPlaying.title, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    NowPlaying.subtitle?.let {
                        Text(it, color = QuietText, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

/** Quick panel → Advanced settings: a menu of About, Customization, Data and storage, Permissions and Testing. */
@Composable
private fun AdvancedScreen(state: ShiftState) {
    val context = LocalContext.current
    // The page shown; Back goes up one level and lands on the item that opened it.
    var page by remember { mutableStateOf("menu") }
    var settingUp by remember { mutableStateOf(false) }
    fun back() {
        page = when (page) { "tabs", "home", "fit", "saver" -> "custom"; "menu" -> { state.advancedOpen = false; state.panelOpen = true; "menu" }; else -> "menu" }
    }
    fun open(id: String) { state.advancedEntry = id; page = id }
    BackHandler { back() }
    val first = remember(page) { androidx.compose.ui.focus.FocusRequester() }
    val entries = listOf("shift", "tv", "custom", "network", "data", "perms", "testing")
    val requesters = remember { entries.associateWith { androidx.compose.ui.focus.FocusRequester() } }
    val title = when (page) {
        "custom" -> "Customization"; "tabs" -> "Tabs"; "home" -> "Home button"; "fit" -> "Screen fit"; "saver" -> "Screensaver"; "tv" -> "About this TV"; "shift" -> "About Shift TV"
        "perms" -> "Permissions"; "testing" -> "Testing"; else -> "Advanced settings"
    }
    Box(Modifier.fillMaxSize().trapFocus().background(Color(0xF7101418)).padding(horizontal = 64.dp, vertical = 32.dp)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if (page != "menu") Text("Advanced settings" + if (page in setOf("tabs", "home", "fit", "saver")) "  \u203A  Customization" else "", color = QuietText, style = MaterialTheme.typography.labelLarge)
                    Text(title, style = MaterialTheme.typography.displaySmall, color = Color.White)
                }
                DialogButton(if (page == "menu") "Done" else "Back", Modifier.width(140.dp)) { back() }
            }
            when (page) {
                "menu" -> {
                    MenuEntry("About Shift TV", "Version, license, and the projects and services Shift TV uses", Modifier.focusRequester(requesters.getValue("shift"))) { open("shift") }
                    MenuEntry("About this TV", "Model, software versions, memory and storage", Modifier.focusRequester(requesters.getValue("tv"))) { open("tv") }
                    MenuEntry("Customization", "Home button, and which tabs show", Modifier.focusRequester(requesters.getValue("custom"))) { open("custom") }
                    MenuEntry("Data and storage", "Saved lists, guides and pictures for Live TV, Music and Games; clear and limits", Modifier.focusRequester(requesters.getValue("data"))) {
                        state.advancedEntry = "data"; state.advancedOpen = false; state.dataOpen = true
                    }
                    MenuEntry("Network", "Connection, speed test, firewall and each app's data use", Modifier.focusRequester(requesters.getValue("network"))) {
                        state.advancedEntry = "network"; state.advancedOpen = false; state.networkOpen = true
                    }
                    MenuEntry("Permissions", "What Shift TV is allowed to do, and one-press setup", Modifier.focusRequester(requesters.getValue("perms"))) { open("perms") }
                    MenuEntry("Testing", "Remote button test", Modifier.focusRequester(requesters.getValue("testing"))) { open("testing") }
                }
                "custom" -> {
                    MenuEntry("Home button", if (HomeTakeover.wanted(context) && HomeTakeover.helperOn(context)) "Opens Shift TV" else "Opens Fire TV home", Modifier.focusRequesterIf(first, true)) { page = "home" }
                    MenuEntry("Tabs", "${Section.entries.size - 1 - state.hiddenTabs.size} of ${Section.entries.size - 1} shown") { page = "tabs" }
                    MenuEntry("Screensaver", when (Screensaver.current(context)) { "shift" -> "Shift TV"; "off" -> "Off"; else -> "Fire TV" }) { page = "saver" }
                    MenuEntry("Screen fit", "Edges cut off? Move Shift TV in from the sides") { page = "fit" }
                }
                "tabs" -> {
                    Text("Hide what you don't use. Hidden tabs keep their settings and come back as they were. Home always shows.", color = QuietText)
                    Section.entries.filter { it != Section.Home }.forEachIndexed { i, sec ->
                        val hidden = sec.name in state.hiddenTabs
                        DialogButton("${sec.title}: ${if (hidden) "Hidden" else "Shown"}", Modifier.focusRequesterIf(first, i == 0)) { state.setTabHidden(sec.name, !hidden) }
                    }
                }
                "home" -> HomeButtonPage(first)
                "saver" -> ScreensaverPage(first)
                "fit" -> {
                    Text("Some TVs crop the picture's edges. Move Shift TV in until the white frame below sits fully on screen. (Fire TV's own Display settings \u2192 Calibrate display does the same for every app.)", color = QuietText)
                    InfoLine("Side margin", "${state.screenMargin}")
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DialogButton("Move in", Modifier.width(180.dp).focusRequesterIf(first, true)) { state.changeScreenMargin(state.screenMargin + 8) }
                        DialogButton("Move out", Modifier.width(180.dp)) { state.changeScreenMargin(state.screenMargin - 8) }
                        DialogButton("Reset", Modifier.width(140.dp)) { state.changeScreenMargin(48) }
                    }
                }
                "perms" -> {
                    val usb = GameLibrary.hasAnyAccess(context)
                    val usage = AppCloser.hasUsageAccess(context)
                    val adb = SelfSetup.isSetUp(context)
                    Text("Fire TV hides some permissions. One-press setup turns them on through the TV's ADB debugging, after you allow it once on screen.", color = QuietText)
                    InfoLine("One-press setup", if (adb) "Done" else "Not yet")
                    InfoLine("USB and file access", if (usb) "Allowed" else "Not allowed")
                    InfoLine("Recently used apps", if (usage) "Allowed" else "Not allowed")
                    InfoLine("Silent installs and updates", if (adb) "Allowed" else "Asks each time")
                    DialogButton("Set up permissions (one press)", Modifier.focusRequesterIf(first, true)) { settingUp = true }
                    Text("To undo: Fire TV Settings \u2192 My Fire TV \u2192 Developer options \u2192 Revoke USB debugging authorizations.", color = QuietText, style = MaterialTheme.typography.labelMedium)
                }
                "testing" -> {
                    Text("Remote button test", color = Accent, style = MaterialTheme.typography.titleMedium)
                    Text("Press any button on the remote or a controller. If it reaches Shift TV, it shows here.", color = QuietText)
                    Box(Modifier.focusRequesterIf(first, true).focusable())
                    Text(state.lastKey?.let { "Last button: $it" } ?: "Waiting for a button\u2026", color = Color.White, style = MaterialTheme.typography.headlineSmall)
                    // Can Shift TV pick an antenna channel by typing its number? (The guide by ZIP code needs this.)
                    Text("Antenna tuning test", color = Accent, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                    Text("Enter a channel you get with your antenna (like 5.1), then try each way. Watch whether the TV switches to that channel, then press Back to return.", color = QuietText)
                    var tuneNumber by remember { mutableStateOf("") }
                    var askingNumber by remember { mutableStateOf(false) }
                    DialogButton(if (tuneNumber.isBlank()) "Enter a channel number" else "Channel: $tuneNumber (change)") { askingNumber = true }
                    if (tuneNumber.isNotBlank()) {
                        listOf(
                            Triple("1. Fire TV's player, 5.1 typed with a dot", "firetv", "KEYCODE_PERIOD"),
                            Triple("2. Fire TV's player, 5-1 typed with a dash", "firetv", "KEYCODE_MINUS"),
                            Triple("3. The tuner itself, with a dot", "tuner", "KEYCODE_PERIOD"),
                            Triple("4. The tuner itself, with a dash", "tuner", "KEYCODE_MINUS"),
                            Triple("5. Shift TV's own player, with a dot", "shifttv", "KEYCODE_PERIOD"),
                            Triple("6. Shift TV's own player, with a dash", "shifttv", "KEYCODE_MINUS"),
                        ).forEach { (label, player, sep) -> DialogButton(label) { Antenna.tuneTest(context, tuneNumber, player, sep) } }
                    }
                    if (Antenna.lastTune.isNotBlank()) TestingLine("Last try: " + Antenna.lastTune)
                    if (LiveTvActivity.status.isNotBlank()) TestingLine("Shift TV's player: " + LiveTvActivity.status + (if (LiveTvActivity.keys.isNotBlank()) "; keys:" + LiveTvActivity.keys else ""))
                    Text("Guide reading test", color = Accent, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                    Text("Opens Fire TV's Live TV and its guide, and reads the guide's text. Wait about 15 seconds, press Back to return here, then scroll down to see what it read.", color = QuietText)
                    DialogButton("Read Fire TV's guide") { Antenna.guideReadTest(context) }
                    Antenna.lastGuideRead.forEach { TestingLine(it) }
                    Text("Last Fire TV channel change", color = Accent, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                    FireGuide.log.ifEmpty { listOf("None yet. Pick a Fire TV channel in Live TV, then come back here.") }.forEach { TestingLine(it) }
                    if (askingNumber) NameDialog("Channel number (like 5.1)", tuneNumber, onDone = { tuneNumber = it.trim(); askingNumber = false }, onDismiss = { askingNumber = false }, maxLength = 8)
                    // What the antenna scan and the home-screen helper did, to diagnose from a photo.
                    Text("Fire TV channels", color = Accent, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                    Text("One-press setup: " + if (SelfSetup.isSetUp(context)) "done" else "not done", color = QuietText)
                    val channelInfo by androidx.compose.runtime.produceState(listOf("Checking Fire TV's channel list and looking for channel databases\u2026 (this can take up to a minute)")) {
                        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { LiveTv.diagnose(context) }
                    }
                    channelInfo.forEach { TestingLine(it) }
                    Antenna.describeInputs(context).ifEmpty { listOf("No TV inputs found") }.forEach { TestingLine(it) }
                    Text("Recent screens (newest first)", color = Accent, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                    HomeWatcher.recent().take(10).ifEmpty { listOf("None yet (the home-screen helper may be off)") }.forEach { TestingLine(it) }
                }
                "tv" -> AboutTv(context, first)
                "shift" -> AboutShift(context, first)
            }
        }
    }
    if (page == "fit") Box(Modifier.fillMaxSize().padding(horizontal = state.screenMargin.dp, vertical = (24 + (state.screenMargin - 48).coerceAtLeast(0) / 2).dp).border(4.dp, Color.White))
    androidx.compose.runtime.LaunchedEffect(page) {
        runCatching { if (page == "menu") requesters.getValue(state.advancedEntry).requestFocus() else first.requestFocus() }
    }
    if (settingUp) OnePressSetupDialog { settingUp = false }
}

@Composable
private fun MenuEntry(title: String, detail: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        border = focusRing(RoundedCornerShape(12.dp)),
        glow = focusGlow(),
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.01f),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color(0xFF1B222A), focusedContainerColor = Color(0xFF2B3A4E)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium)
                Text(detail, color = QuietText, style = MaterialTheme.typography.bodySmall)
            }
            Text("\u203A", color = QuietText, style = MaterialTheme.typography.titleLarge)
        }
    }
}

/** A label and value. Selectable, so long pages scroll as the remote moves down them. */
/** A line on the Testing page. Each can take the highlight, so Down scrolls through all of them. */
@Composable
private fun TestingLine(text: String) {
    var focused by remember { mutableStateOf(false) }
    Text(
        text, color = if (focused) Color.White else QuietText, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.focusable()
            .background(if (focused) Color(0x33FFFFFF) else Color.Transparent, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun InfoLine(label: String, value: String, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .background(if (focused) Color(0xFF2B3A4E) else Color.Transparent, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(label, color = QuietText, modifier = Modifier.width(260.dp))
        Text(value, color = Color.White)
    }
}

private fun sysProp(name: String): String? = runCatching {
    Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as String
}.getOrNull()?.ifBlank { null }

@Composable
private fun AboutTv(context: android.content.Context, first: androidx.compose.ui.focus.FocusRequester) {
    val am = context.getSystemService(android.app.ActivityManager::class.java)
    val mem = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    val stat = android.os.StatFs(context.filesDir.path)
    val mode = (context as? android.app.Activity)?.windowManager?.defaultDisplay?.mode
    InfoLine("Model", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}", Modifier.focusRequesterIf(first, true))
    InfoLine("Fire OS", sysProp("ro.build.version.name") ?: sysProp("ro.build.mktg.fireos") ?: "Not reported")
    InfoLine("Android", "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
    InfoLine("Software build", android.os.Build.DISPLAY)
    InfoLine("Security update", android.os.Build.VERSION.SECURITY_PATCH)
    if (android.os.Build.VERSION.SDK_INT >= 31) InfoLine("Chip", "${android.os.Build.SOC_MANUFACTURER} ${android.os.Build.SOC_MODEL}")
    InfoLine("Processor cores", Runtime.getRuntime().availableProcessors().toString())
    InfoLine("Memory", "${formatBytes(mem.availMem)} free of ${formatBytes(mem.totalMem)}")
    InfoLine("Storage", "${formatBytes(stat.availableBytes)} free of ${formatBytes(stat.totalBytes)}")
    mode?.let { InfoLine("Screen", "${it.physicalWidth} \u00d7 ${it.physicalHeight} at ${it.refreshRate.toInt()} Hz") }
}

@Composable
private fun AboutShift(context: android.content.Context, first: androidx.compose.ui.focus.FocusRequester) {
    var confirmUninstall by remember { mutableStateOf(false) }
    InfoLine("Version", "Build ${Updater.installedVersionCode(context)}", Modifier.focusRequesterIf(first, true))
    InfoLine("Published by", "Irlovitt \u00b7 github.com/Irlovitt/shift-tv")
    InfoLine("License", "GNU GPL v3 (free and open source)")
    InfoLine("Privacy", "No ads, no analytics, no accounts; settings stay on this TV")
    Text("Built with", color = Accent, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
    listOf(
        "LibretroDroid (GPLv3) and Lemuroid's emulator cores" to "Games",
        "Moonlight streaming core (GPLv3)" to "Stream from your PC",
        "AndroidX Media3 (Apache 2.0)" to "Video, TV and music playback",
        "smbj (Apache 2.0)" to "Network shares",
        "dadb (Apache 2.0)" to "One-press setup and installs",
        "Jetpack Compose for TV (Apache 2.0)" to "The interface",
    ).forEach { (k, v) -> InfoLine(v, k) }
    Text("Information from", color = Accent, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
    listOf(
        "Game pictures" to "libretro-thumbnails",
        "Game descriptions" to "Wikipedia (CC BY-SA 4.0)",
        "Radio stations" to "Radio Browser and SomaFM",
        "Free TV channels and guides" to "Pluto TV, Samsung TV Plus, Plex, Roku and others via community lists (i.mjh.nz, BuddyChewChew, Free-TV)",
        "Updates" to "GitHub releases of this project",
    ).forEach { (k, v) -> InfoLine(k, v) }
    Text("Remove Shift TV", color = Accent, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
    DialogButton("Uninstall Shift TV") { confirmUninstall = true }
    if (confirmUninstall) {
        ShiftDialog(title = "Uninstall Shift TV?", onDismiss = { confirmUninstall = false }) { focus ->
            Text(
                "Fire TV's own home screen comes back. Shift TV's profiles, layouts and settings are deleted. " +
                    "Apps you installed stay. Anything turned off during the privacy cleanup stays off until you run the restore script.",
                color = QuietText,
            )
            DialogButton("Cancel", Modifier.focusRequesterIf(focus, true)) { confirmUninstall = false }
            DialogButton("Uninstall") {
                confirmUninstall = false
                runCatching {
                    context.startActivity(
                        android.content.Intent(android.content.Intent.ACTION_DELETE, android.net.Uri.parse("package:${context.packageName}"))
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
        }
    }
}

/** Advanced → Customization → Home button: make the Home button and startup open Shift. */
@Composable
private fun HomeButtonPage(first: androidx.compose.ui.focus.FocusRequester) {
    val context = LocalContext.current
    var helper by remember { mutableStateOf(HomeTakeover.active(context)) }
    var wanted by remember { mutableStateOf(HomeTakeover.wanted(context)) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var settingUp by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    val active = helper && wanted
    // Back from Fire TV's settings: see whether the helper was turned on there.
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                helper = HomeTakeover.active(context)
                if (HomeTakeover.helperOn(context) && manual) { HomeTakeover.setWanted(context, true); wanted = true; manual = false; message = null }
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    fun switch(on: Boolean) {
        if (busy) return
        if (!SelfSetup.isSetUp(context)) { settingUp = true; return }
        busy = true; message = null
        Thread {
            HomeTakeover.lastRoute = ""
            // Routes in order: the accessibility helper, Shift TV as the real home screen, the watcher.
            val ok = if (on) {
                HomeTakeover.setHelper(context, true) || HomeTakeover.trySetRealHome(context) || HomeTakeover.startWatcher(context)
            } else {
                HomeTakeover.setHelper(context, false)
                HomeTakeover.stopWatcher(context)
                if (HomeTakeover.isRealHome(context)) HomeTakeover.restoreAmazonHome(context)
                true
            }
            if (ok) HomeTakeover.setWanted(context, on)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                busy = false; helper = HomeTakeover.active(context); wanted = HomeTakeover.wanted(context)
                message = when {
                    !ok -> (SelfSetup.lastShellError?.let { "That didn't work: $it." } ?: "That didn't work: Fire TV turned each way down.") +
                        HomeTakeover.lastRoute.let { if (it.isBlank()) "" else "\n$it" }
                    on && HomeTakeover.isRealHome(context) -> "Done: Shift TV is now the TV's home screen."
                    on && HomeTakeover.watcherWanted(context) -> "Done: Shift TV watches for Fire TV's home and opens instead (Fire OS 14 doesn't allow the helper)."
                    else -> null
                }
                manual = !ok
            }
        }.start()
    }
    Text("Fire TV doesn't let you choose a different home screen, so Shift TV uses a small accessibility helper: whenever Fire TV's home comes up \u2014 the Home button, turning the TV on, leaving an app \u2014 Shift TV opens instead. The helper only sees which app is in front, never what's on screen.", color = QuietText)
    InfoLine("Home button opens", if (active) "Shift TV" else "Fire TV home")
    DialogButton(
        when { busy -> "Working\u2026"; active -> "Let Fire TV home come back"; else -> "Make the Home button open Shift TV" },
        Modifier.focusRequesterIf(first, true),
    ) { switch(!active) }
    if (active) DialogButton("Open Fire TV home once") { HomeTakeover.openFireTvHome(context) }
    message?.let { Text(it, color = Accent) }
    if (manual && !active) {
        // Without ADB: the viewer turns the helper on in Fire TV's own accessibility settings.
        Text("You can turn it on yourself instead: in the Fire TV settings that open, find Shift TV (under Accessibility, sometimes under \"Downloaded\" or \"Installed services\"), turn it on and confirm. Then press Back to come here. If Fire TV says it's a restricted setting, open Settings \u2192 Applications \u2192 Manage installed applications \u2192 Shift TV, choose Allow restricted settings, and try again.", color = QuietText)
        DialogButton("Open Fire TV's accessibility settings") {
            HomeTakeover.setWanted(context, true)
            listOf(
                android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS),
                android.content.Intent(android.provider.Settings.ACTION_SETTINGS),
            ).any { runCatching { context.startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
        }
    }
    Text("You may see Fire TV's home flash for a moment before Shift TV appears. Fire TV settings, profiles and Alexa still work as usual.", color = QuietText, style = MaterialTheme.typography.labelMedium)
    if (settingUp) OnePressSetupDialog { ok -> settingUp = false; if (ok) switch(true) }
}

/** Advanced → Customization → Screensaver: Shift's, Fire TV's, or none. */
@Composable
private fun ScreensaverPage(first: androidx.compose.ui.focus.FocusRequester) {
    val context = LocalContext.current
    var current by remember { mutableStateOf(Screensaver.current(context)) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var settingUp by remember { mutableStateOf(false) }
    fun choose(which: String) {
        if (busy) return
        if (!SelfSetup.isSetUp(context)) { settingUp = true; return }
        busy = true; message = null
        Thread {
            val ok = Screensaver.set(context, which)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                busy = false; current = Screensaver.current(context)
                if (!ok) message = "Fire TV didn't accept that. Make sure ADB debugging is on, then try again."
            }
        }.start()
    }
    Text("When the TV sits idle, Shift TV's screensaver shows artwork from your Plex server or movies, the time, and what's playing, moving slowly so nothing burns in. It starts after the idle time set in Fire TV's own Display settings.", color = QuietText)
    InfoLine("Now using", when (current) { "shift" -> "Shift TV"; "off" -> "None (the screen stays as is until the TV sleeps)"; else -> "Fire TV's screensaver" })
    DialogButton(if (busy) "Working\u2026" else "Use Shift TV's screensaver", Modifier.focusRequesterIf(first, true)) { choose("shift") }
    DialogButton("Use Fire TV's screensaver") { choose("firetv") }
    DialogButton("No screensaver") { choose("off") }
    if (current == "shift") DialogButton("Preview") { Thread { Screensaver.preview(context) }.start() }
    message?.let { Text(it, color = Accent) }
    if (settingUp) OnePressSetupDialog { ok -> settingUp = false; if (ok) choose("shift") }
}
