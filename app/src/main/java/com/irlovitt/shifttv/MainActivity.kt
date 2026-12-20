package com.irlovitt.shifttv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

/** A screen with a very long list can take over double-tap jumps (returns true when handled). */
object Jump {
    var handler: ((Int) -> Boolean)? = null
}

class MainActivity : ComponentActivity() {

    /** Bumped on every resume so the app list refreshes after installs and uninstalls. */
    private var resumeCount by mutableIntStateOf(0)

    private lateinit var state: ShiftState

    /** Navigation clicks; created once, released with the activity. */
    private var sounds: NavSounds? = null

    /** Shows "Who's watching?" when the TV wakes. */
    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON) state.maybeShowPicker()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        state = ShiftState(Store(this), applicationContext)
        state.lastCrash = CrashLog.takeLast(this)
        Thread { runCatching { DataStore.trimArtwork(this) } }.start()
        sounds = runCatching { NavSounds(this) }.getOrNull()
        if (savedInstanceState == null) {
            state.maybeShowPicker()
            // Brings the firewall back if Android stopped it; does nothing when no apps are blocked.
            if (state.blockedApps.isNotEmpty()) FirewallVpnService.apply(this)
        }
        ContextCompat.registerReceiver(
            this, screenOnReceiver, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        setContent {
            ShiftScrolling { ShiftApp(state = state, refreshKey = resumeCount) }
        }
    }

    override fun onDestroy() {
        unregisterReceiver(screenOnReceiver)
        sounds?.release()
        sounds = null
        super.onDestroy()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // The Home button (via the takeover helper) brings Shift back: go to the Home tab, close overlays.
        state.panelOpen = false; state.advancedOpen = false; state.dataOpen = false; state.networkOpen = false
        state.homePressed++
    }

    override fun onStop() {
        super.onStop()
        // Leaving Shift (Fire TV settings, an app, an update) closes Quick settings, so coming back
        // lands on the screen underneath instead of a panel left open.
        state.panelOpen = false
    }

    override fun onResume() {
        super.onResume()
        resumeCount++
        state.homeRefresh++
        // Keep the Home button watcher running (Fire OS 14), in case Fire TV stopped it.
        if (HomeTakeover.watcherWanted(this) && HomeTakeover.wanted(this)) HomeWatchService.start(this)
    }

    /** Set when Menu was held long enough to open the Home editor, so its release doesn't also open the panel. */
    private var menuLongPressed = false

    /**
     * The remote's Settings and Menu buttons open the quick panel, when Fire OS passes them to Shift.
     * Holding Menu opens the Home screen editor.
     */
    // Double-tap a direction: the second tap moves three places instead of one.
    private var lastSideKey = 0
    private var lastSideTime = 0L
    private var sweeping = false
    private val sweepHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun sweep(keyCode: Int) {
        sweeping = true
        var steps = 0
        val step = object : Runnable {
            override fun run() {
                if (steps >= 3 || !sweeping) { sweeping = false; return }
                val t = android.os.SystemClock.uptimeMillis()
                super@MainActivity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, keyCode, 0))
                super@MainActivity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, keyCode, 0))
                steps++
                // A short pause lets long rows load the next tiles as focus moves.
                sweepHandler.postDelayed(this, 8)
            }
        }
        sweepHandler.post(step)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            event.keyCode in setOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)
        ) {
            if (sweeping) { sweeping = false; return true } // any press stops a run in progress
            val now = android.os.SystemClock.uptimeMillis()
            val double = event.keyCode == lastSideKey && now - lastSideTime < 250
            lastSideKey = event.keyCode; lastSideTime = now
            if (double) {
                lastSideTime = 0
                if (state.navSounds) sounds?.playSelect()
                sweep(event.keyCode)
                return true
            }
        }
        if (sweeping) return super.dispatchKeyEvent(event)
        if (state.navSounds && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> sounds?.playMove()
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                    if (event.repeatCount == 0) sounds?.playSelect()
                KeyEvent.KEYCODE_BACK -> if (event.repeatCount == 0) sounds?.playBack()
            }
        }
        if (event.action == KeyEvent.ACTION_UP) {
            state.lastKey = "${KeyEvent.keyCodeToString(event.keyCode)} (${event.keyCode})"
        }
        when (event.keyCode) {
            // The mic button sends SEARCH once Alexa is off; for now it opens the quick panel.
            KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_ASSIST -> {
                if (event.action == KeyEvent.ACTION_UP) state.panelOpen = !state.panelOpen
                return true
            }
            KeyEvent.KEYCODE_SETTINGS -> {
                if (event.action == KeyEvent.ACTION_UP) state.panelOpen = !state.panelOpen
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0 && !menuLongPressed) {
                    menuLongPressed = true
                    state.panelOpen = false
                    state.editorOpen = true
                } else if (event.action == KeyEvent.ACTION_UP) {
                    if (!menuLongPressed) state.panelOpen = !state.panelOpen
                    menuLongPressed = false
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
