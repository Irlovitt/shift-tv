package com.irlovitt.shifttv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

/** Shift's in-game menu. Opening it pauses the game; the choice goes back to [GameActivity]. */
class PauseMenuActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val hasState = intent.getBooleanExtra(EXTRA_HAS_STATE, false)
        val console = intent.getStringExtra(EXTRA_CONSOLE)?.let { runCatching { Console.valueOf(it) }.getOrNull() }

        fun choose(action: String?) {
            if (action == null) setResult(Activity.RESULT_CANCELED)
            else setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_ACTION, action))
            finish()
        }

        setContent {
            MaterialTheme {
                var showControls by remember { mutableStateOf(false) }
                if (showControls && console != null) {
                    ControlsPage(console) { showControls = false }
                    return@MaterialTheme
                }
                val first = remember { FocusRequester() }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.width(440.dp).background(PanelColor, RoundedCornerShape(16.dp)).padding(24.dp),
                    ) {
                        Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White)
                        Text("Paused", color = QuietText)
                        DialogButton("Resume", Modifier.focusRequesterIf(first, true)) { choose(null) }
                        DialogButton("Save progress here") { choose(ACTION_SAVE) }
                        if (hasState) DialogButton("Go back to saved progress") { choose(ACTION_LOAD) }
                        if (console != null) DialogButton("Controls") { showControls = true }
                        DialogButton("Restart game") { choose(ACTION_RESTART) }
                        DialogButton("Quit to Shift TV") { choose(ACTION_QUIT) }
                        Text("In-game saves are kept automatically.", color = QuietText, style = MaterialTheme.typography.labelMedium)
                    }
                }
                LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
            }
        }
    }

    companion object {
        const val EXTRA_TITLE = "title"
        const val EXTRA_HAS_STATE = "has_state"
        const val EXTRA_CONSOLE = "console"
        const val EXTRA_ACTION = "action"
        const val ACTION_SAVE = "save"
        const val ACTION_LOAD = "load"
        const val ACTION_RESTART = "restart"
        const val ACTION_QUIT = "quit"
    }
}

/** Shows what each controller button does in this console's games, and lets the viewer change it. */
@Composable
private fun ControlsPage(console: Console, onBack: () -> Unit) {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val map = remember(version) { ControllerMap.custom(context, console) }
    var waiting by remember { mutableStateOf<ControllerMap.ConsoleButton?>(null) }
    val first = remember { FocusRequester() }
    androidx.activity.compose.BackHandler { if (waiting != null) waiting = null else onBack() }
    Box(
        Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            val target = waiting ?: return@onPreviewKeyEvent false
            val code = e.nativeKeyEvent.keyCode
            if (code !in ControllerMap.physicalButtons) return@onPreviewKeyEvent false
            if (e.nativeKeyEvent.action == android.view.KeyEvent.ACTION_UP) {
                ControllerMap.assign(context, console, code, target.retro)
                waiting = null
                version++
            }
            true
        },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.width(620.dp).background(PanelColor, RoundedCornerShape(16.dp)).padding(24.dp),
        ) {
            Text("${console.label} controls", style = MaterialTheme.typography.titleLarge, color = Color.White)
            val w = waiting
            Text(
                if (w != null) "Press the controller button you want for ${console.label} ${w.label}\u2026 (Back cancels)"
                else "Choose a button to change it, then press the controller button you want. Buttons swap, so nothing is lost.",
                color = if (w != null) Accent else QuietText,
            )
            ControllerMap.buttons(console).forEachIndexed { i, b ->
                val physical = ControllerMap.physicalFor(map, b.retro)?.let { ControllerMap.physicalName(it) } ?: "not set"
                DialogButton("${b.label}   \u2190   $physical", Modifier.focusRequesterIf(first, i == 0)) { waiting = b }
            }
            Text("D-pad and left stick move. Back, the Home button or Select + Start opens the menu.", color = QuietText, style = MaterialTheme.typography.labelMedium)
            DialogButton("Reset to default") { ControllerMap.reset(context, console); version++ }
            DialogButton("Done") { onBack() }
        }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
}
