@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text

/** Full-screen editor for the Home screen: rows, the Pinned row and the banner. */
@Composable
fun HomeEditor(state: ShiftState, labelFor: (String) -> String) {
    val undo = remember { mutableStateListOf<HomeLayout>() }
    val first = remember { FocusRequester() }
    var rowFor by remember { mutableStateOf<String?>(null) }
    var renamingRow by remember { mutableStateOf<String?>(null) }
    var pinnedOpen by remember { mutableStateOf(false) }
    var pinnedItem by remember { mutableStateOf<String?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current

    fun change(next: HomeLayout) {
        if (next == state.layout) return
        undo.add(state.layout)
        state.updateLayout(next)
    }

    BackHandler { state.editorOpen = false }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .trapFocus()
            .background(Color(0xF7101418))
            .padding(horizontal = 96.dp, vertical = 40.dp),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.width(640.dp).verticalScroll(rememberScrollState()),
        ) {
            Text("Edit Home screen", style = MaterialTheme.typography.displaySmall, color = Color.White)
            Text("Select a row to move, hide, rename or resize it. Changes save as you go.", color = QuietText)
            Spacer(Modifier.height(4.dp))

            DialogButton(
                "Featured banner: ${if (state.layout.bannerOn) "On" else "Off"}",
                Modifier.focusRequesterIf(first, true),
            ) { change(state.layout.copy(bannerOn = !state.layout.bannerOn)) }

            state.layout.rows.forEachIndexed { index, row ->
                RowCard(index + 1, row, extra = if (row.id == "pinned") "${state.layout.pinned.size} pinned" else ROW_ABOUT[row.id]) {
                    rowFor = row.id
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                if (undo.isNotEmpty()) {
                    DialogButton("Undo", Modifier.weight(1f)) {
                        state.updateLayout(undo.removeAt(undo.lastIndex))
                    }
                }
                DialogButton("Reset Home", Modifier.weight(1f)) { confirmReset = true }
                DialogButton("Done", Modifier.weight(1f)) { state.editorOpen = false }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    rowFor?.let { id ->
        val row = state.layout.rows.firstOrNull { it.id == id }
        if (row == null) {
            rowFor = null
        } else {
            ShiftDialog(title = row.displayTitle(), onDismiss = { rowFor = null }) { focus ->
                DialogButton("Move up", Modifier.focusRequesterIf(focus, true)) { change(state.layout.moveRow(id, -1)) }
                DialogButton("Move down") { change(state.layout.moveRow(id, 1)) }
                DialogButton(if (row.visible) "Hide row" else "Show row") { change(state.layout.toggleRow(id)) }
                DialogButton("Rename") { rowFor = null; renamingRow = id }
                DialogButton("Tiles: ${row.tilesLabel()}") { change(state.layout.cycleTiles(id)) }
                if (id == "pinned") {
                    DialogButton("Arrange pinned items") { rowFor = null; pinnedOpen = true }
                }
                if (id == "continue") {
                    DialogButton("Clear Continue") { rowFor = null; confirmClear = true }
                }
                DialogButton("Done") { rowFor = null }
            }
        }
    }

    renamingRow?.let { id ->
        val row = state.layout.rows.firstOrNull { it.id == id }
        NameDialog(
            title = "Rename row",
            initial = row?.displayTitle() ?: "",
            onDone = { name -> renamingRow = null; change(state.layout.renameRow(id, name)) },
            onDismiss = { renamingRow = null },
        )
    }

    if (pinnedOpen) {
        ShiftDialog(title = "Pinned items", onDismiss = { pinnedOpen = false }) { focus ->
            if (state.layout.pinned.isEmpty()) {
                Text("Nothing pinned yet. Hold OK on any app or folder and choose Pin to Home.", color = QuietText)
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.height(320.dp).verticalScroll(rememberScrollState()),
            ) {
                state.layout.pinned.forEachIndexed { index, id ->
                    DialogButton("${index + 1}. ${labelFor(id)}", Modifier.focusRequesterIf(focus, index == 0)) {
                        pinnedItem = id
                    }
                }
                DialogButton("Done", Modifier.focusRequesterIf(focus, state.layout.pinned.isEmpty())) { pinnedOpen = false }
            }
        }
    }

    pinnedItem?.let { id ->
        ShiftDialog(title = labelFor(id), onDismiss = { pinnedItem = null }) { focus ->
            DialogButton("Move earlier", Modifier.focusRequesterIf(focus, true)) { change(state.layout.movePinned(id, -1)) }
            DialogButton("Move later") { change(state.layout.movePinned(id, 1)) }
            DialogButton("Unpin") { pinnedItem = null; change(state.layout.unpin(id)) }
            DialogButton("Done") { pinnedItem = null }
        }
    }

    if (confirmClear) {
        ShiftDialog(title = "Clear Continue?", onDismiss = { confirmClear = false }) { focus ->
            Text("Empties ${state.activeProfile.name}'s Continue row. Other profiles keep theirs.", color = QuietText)
            DialogButton("Cancel", Modifier.focusRequesterIf(focus, true)) { confirmClear = false }
            DialogButton("Clear") { confirmClear = false; History.clearContinue(context); state.homeRefresh++ }
        }
    }

    if (confirmReset) {
        ShiftDialog(title = "Reset Home?", onDismiss = { confirmReset = false }) { focus ->
            Text("Rows go back to the default order and settings, and pinned items are cleared. Your app order and folders stay.", color = QuietText)
            DialogButton("Cancel", Modifier.focusRequesterIf(focus, true)) { confirmReset = false }
            DialogButton("Reset") { confirmReset = false; change(HomeLayout()) }
        }
    }
}

@Composable
private fun RowCard(position: Int, row: RowConfig, extra: String?, onClick: () -> Unit) {
    Surface(
        border = focusRing(shape = RoundedCornerShape(12.dp)),
        glow = focusGlow(),
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(12.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(PanelColor)
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            Text("$position", color = QuietText, style = MaterialTheme.typography.titleLarge, modifier = Modifier.width(36.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(row.displayTitle(), color = if (row.visible) Color.White else QuietText, style = MaterialTheme.typography.titleMedium)
                val details = listOfNotNull(if (row.visible) "Shown" else "Hidden", row.tilesLabel(), extra).joinToString(" · ")
                Text(details, color = QuietText, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
