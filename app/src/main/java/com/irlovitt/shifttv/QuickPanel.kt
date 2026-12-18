@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Slide-in panel from the right: profiles, volume and shortcuts. */
@Composable
fun QuickPanel(state: ShiftState) {
    var settingUpPerms by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
    editing?.let { id -> ProfileEditor(state, id) { editing = null } }
    var closingApps by remember { mutableStateOf(false) }
    var confirmUninstall by remember { mutableStateOf(false) }
    BackHandler { state.panelOpen = false }

    Box(
        contentAlignment = Alignment.CenterEnd,
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000)),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxHeight()
                .width(420.dp)
                .background(PanelColor)
                .trapFocus()
                .verticalScroll(rememberScrollState())
                .padding(28.dp),
        ) {
            Text("Quick settings", style = MaterialTheme.typography.headlineSmall, color = Color.White)

            SectionLabel("Profile")
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                state.profiles.forEach { profile ->
                    val isActive = profile.id == state.activeProfileId
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Surface(
                            border = focusRing(shape = CircleShape),
                            glow = focusGlow(),
                            // Your own circle opens its settings (name, picture, PIN lock); another switches to it.
                            onClick = {
                                when {
                                    isActive -> state.guarded("Enter the PIN to edit profiles") { editing = profile.id }
                                    state.activeProfile.kids && !profile.kids -> state.guarded("Enter the PIN to leave this kids profile") { state.requestSwitch(profile.id) }
                                    else -> state.requestSwitch(profile.id)
                                }
                            },
                            shape = ClickableSurfaceDefaults.shape(shape = CircleShape),
                            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
                            modifier = if (isActive) Modifier.focusRequester(first) else Modifier,
                        ) {
                            Avatar(profile, 56.dp)
                        }
                        Text(
                            text = profile.name,
                            color = if (isActive) Color.White else QuietText,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
            DialogButton("Add profile") { state.guarded("Enter the PIN to add a profile") { adding = true } }
            if (state.profiles.size > 1) {
                DialogButton("\"Who's watching?\" on wake: ${if (state.pickerOnWake) "On" else "Off"}") {
                    state.updatePickerOnWake(!state.pickerOnWake)
                }
            }

            SectionLabel("Volume")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                Button(border = buttonRing(), glow = buttonGlow(), onClick = { adjustVolume(context, AudioManager.ADJUST_LOWER) }) { Text("−") }
                Button(border = buttonRing(), glow = buttonGlow(), onClick = { adjustVolume(context, AudioManager.ADJUST_TOGGLE_MUTE) }) { Text("Mute") }
                Button(border = buttonRing(), glow = buttonGlow(), onClick = { adjustVolume(context, AudioManager.ADJUST_RAISE) }) { Text("+") }
            }

            SectionLabel("Sounds")
            DialogButton("Navigation sounds: ${if (state.navSounds) "On" else "Off"}") {
                state.updateNavSounds(!state.navSounds)
            }

            SectionLabel("Home screen")
            DialogButton("Edit Home screen") {
                state.guarded("Enter the PIN to edit the home screen") {
                    state.panelOpen = false
                    state.editorOpen = true
                }
            }

            SectionLabel("Controllers and remotes")
            DialogButton("Pair, check battery or forget devices") {
                state.panelOpen = false
                state.controllersOpen = true
            }

            SectionLabel("Advanced")
            DialogButton("Advanced settings: about, customization, network, data, permissions, testing") {
                state.guarded("Enter the PIN to open Advanced settings") {
                    state.panelOpen = false
                    state.advancedOpen = true
                }
            }

            SectionLabel("System")
            val snapshot by rememberSystemSnapshot()
            SystemStatsSection(snapshot)
            DialogButton("Close apps") { state.guarded("Enter the PIN to close apps") { closingApps = true } }
            DialogButton("Stats on screen: ${if (state.statsOverlay) "On" else "Off"}") {
                state.updateStatsOverlay(!state.statsOverlay)
            }

            SectionLabel("Shift TV updates")
            val update = state.update
            val progress = state.updateProgress
            var checking by remember { mutableStateOf(false) }
            Text(
                when {
                    progress != null && progress >= 100 && SelfSetup.isSetUp(context) -> "Installing… Shift TV will close and reopen by itself in a few seconds. Press the button to cancel."
                    progress != null && progress >= 100 -> "Installing… On the next screen, press Right to reach Update (it can be hard to see), then OK. Press the button here to cancel."
                    progress != null -> "Downloading update… $progress%"
                    update != null -> "Build ${update.versionCode} is available (you have ${Updater.installedVersionCode(context)})."
                    else -> "Up to date (build ${Updater.installedVersionCode(context)})."
                },
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
            )
            // One button throughout, so the highlight never jumps away: while it works it grays out
            // and fills like a progress bar.
            UpdateButton(
                label = if (update != null) "Update now" else "Check for updates",
                busy = progress != null || checking,
                percent = if (checking) null else progress,
                onCancel = {
                    // Pressed while working: stop, so the update can be started again.
                    Updater.job?.cancel()
                    AppDownloads.abandon(context, Updater.session)
                    checking = false
                    state.updateProgress = null
                    state.updateNote = "Update canceled. Choose Update now to try again."
                },
            ) {
                    state.updateNote = null
                    Updater.job = Updater.scope.launch {
                        checking = update == null
                        val target = update ?: withContext(Dispatchers.IO) { Updater.check(context) }.also { state.update = it }
                        checking = false
                        if (target == null) return@launch
                        if (!SelfSetup.isSetUp(context) && !AppDownloads.canInstall(context)) {
                            state.updateNote = "Shift TV isn't allowed to install updates yet. Turn on Install unknown apps for Shift TV (opening it now), or run one-press setup in Advanced → Permissions."
                            AppDownloads.openInstallPermission(context)
                            return@launch
                        }
                        state.updateProgress = 0
                        AppDownloads.outcomes.value = null
                        val id = withContext(Dispatchers.IO) {
                            Updater.downloadAndInstall(context, target, { !isActive }) { p -> Updater.scope.launch { state.updateProgress = p } }
                        }
                        if (id == null) {
                            state.updateProgress = null
                            state.updateNote = "The update didn't download. Check the internet connection and try again."
                            return@launch
                        }
                        Updater.session = id
                        state.updateProgress = 100
                        // Shift TV restarts when the install works. If it hasn't after 2 minutes (or
                        // Android says no), stop waiting so it can be tried again.
                        val outcome = kotlinx.coroutines.withTimeoutOrNull(120_000) {
                            AppDownloads.outcomes.first { it != null && (id == AppDownloads.SILENT || it.sessionId == id) }
                        }
                        state.updateProgress = null
                        state.updateNote = when {
                            outcome == null -> { AppDownloads.abandon(context, id); "The update didn't finish installing. Choose Update now to try again." }
                            outcome.ok -> null
                            else -> "Android didn't install the update" + (outcome.message?.let { ": $it" } ?: "") + ". Choose Update now to try again."
                        }
                    }
            }
            state.updateNote?.let { Text(it, color = Accent, style = MaterialTheme.typography.bodySmall) }

            SectionLabel("More")
            DialogButton("Fire TV settings") {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                state.panelOpen = false
            }
            DialogButton("Open Fire TV home") {
                state.panelOpen = false
                InstalledApps.openOtherHome(context)
            }
            DialogButton("Close quick settings") { state.panelOpen = false }
            DialogButton("Exit Shift TV") {
                // PIN-protected like Advanced settings, so a locked profile can't leave Shift TV.
                state.guarded("Enter the PIN to exit Shift TV") {
                    state.panelOpen = false
                    InstalledApps.openOtherHome(context)
                    (context as? android.app.Activity)?.finishAndRemoveTask()
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    if (closingApps) {
        CloseAppsDialog(onDismiss = { closingApps = false })
    }

    if (confirmUninstall) {
        ShiftDialog(title = "Uninstall Shift TV?", onDismiss = { confirmUninstall = false }) { focus ->
            Text(
                "Fire TV's own home screen comes back. Shift TV's profiles, layouts and settings are deleted. " +
                    "Apps you installed stay. Alexa and anything turned off during the privacy cleanup stay off until you run the restore script.",
                color = QuietText,
            )
            DialogButton("Cancel", Modifier.focusRequesterIf(focus, true)) { confirmUninstall = false }
            DialogButton("Uninstall") {
                confirmUninstall = false
                state.panelOpen = false
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_DELETE, Uri.parse("package:${context.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
    }

    if (adding) {
        NameDialog(
            title = "New profile",
            initial = "",
            onDone = { name -> adding = false; state.addProfile(name) },
            onDismiss = { adding = false },
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, color = QuietText, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
}

private fun adjustVolume(context: Context, direction: Int) {
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
}

/** The update button: normal when idle; grayed out and filling like a progress bar while it works. */
@Composable
private fun UpdateButton(label: String, busy: Boolean, percent: Int?, onCancel: () -> Unit, onClick: () -> Unit) {
    val fraction = ((percent ?: 0).coerceIn(0, 100)) / 100f
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp)
    Surface(
        onClick = { if (busy) onCancel() else onClick() },
        border = focusRing(shape),
        glow = if (busy) androidx.tv.material3.ClickableSurfaceDefaults.glow() else focusGlow(),
        shape = ClickableSurfaceDefaults.shape(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (busy) Color(0xFF3A434E) else Color(0x33FFFFFF),
            focusedContainerColor = if (busy) Color(0xFF3A434E) else Color.White,
            contentColor = if (busy) Color(0xFFB8C0CA) else Color.White,
            focusedContentColor = if (busy) Color(0xFFB8C0CA) else Color(0xFF101418),
        ),
        modifier = Modifier.fillMaxWidth().height(44.dp),
    ) {
        Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.fillMaxSize()) {
            if (busy) Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Accent.copy(alpha = 0.55f), shape))
            Text(
                when {
                    !busy -> label
                    percent == null -> "Checking for updates\u2026"
                    percent >= 100 -> "Installing\u2026  (OK to cancel)"
                    else -> "Downloading\u2026 $percent%  (OK to cancel)"
                },
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}
