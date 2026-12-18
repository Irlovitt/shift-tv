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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text

val AVATAR_COLORS = listOf(
    Color(0xFF4F8CFF), Color(0xFFE5674B), Color(0xFF3FB68B), Color(0xFFE0A93B),
    Color(0xFFA06CF0), Color(0xFFE05C9A), Color(0xFF2FB5C9), Color(0xFF8A9AAB),
)

@Composable
fun Avatar(profile: Profile, size: Dp) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .background(AVATAR_COLORS[profile.color % AVATAR_COLORS.size], CircleShape),
    ) {
        Text(
            text = profile.icon.ifBlank { profile.name.take(1).uppercase() },
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            fontSize = (size.value * 0.42f).sp,
        )
    }
}

/** Full-screen "Who's watching?" picker. */
@Composable
fun ProfilePicker(state: ShiftState) {
    var adding by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    BackHandler { state.showPicker = false }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xF2101418)),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Who's watching?", style = MaterialTheme.typography.displaySmall, color = Color.White)
            Spacer(Modifier.height(40.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                state.profiles.forEachIndexed { index, profile ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Surface(
                            border = focusRing(shape = CircleShape),
                            glow = focusGlow(),
                            onClick = { if (state.activeProfile.kids && !profile.kids) state.guarded("Enter the PIN to leave this kids profile") { state.requestSwitch(profile.id) } else state.requestSwitch(profile.id) },
                            shape = ClickableSurfaceDefaults.shape(shape = CircleShape),
                            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
                            modifier = if (profile.id == state.activeProfileId || (index == 0 && state.profiles.none { it.id == state.activeProfileId })) {
                                Modifier.focusRequester(first)
                            } else {
                                Modifier
                            },
                        ) {
                            Avatar(profile, 120.dp)
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(profile.name, color = Color.White, style = MaterialTheme.typography.titleMedium)
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Surface(
                        border = focusRing(shape = CircleShape),
                        glow = focusGlow(),
                        onClick = { adding = true },
                        shape = ClickableSurfaceDefaults.shape(shape = CircleShape),
                        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(120.dp).background(PanelColor, CircleShape)) {
                            Text("+", color = Color.White, fontSize = 48.sp)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("Add profile", color = QuietText, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    if (adding) {
        NameDialog(
            title = "New profile",
            initial = "",
            onDone = { name -> adding = false; state.addProfile(name) },
            onDismiss = { adding = false },
        )
    }
}

val PROFILE_ICONS = listOf("", "\uD83D\uDE00", "\uD83D\uDE0E", "\uD83E\uDD16", "\uD83D\uDC31", "\uD83D\uDC36", "\uD83E\uDD8A", "\uD83D\uDC3C",
    "\uD83E\uDD84", "\uD83D\uDC09", "\uD83D\uDE80", "\u26BD", "\uD83C\uDFAE", "\uD83C\uDFB8", "\uD83C\uDF1F", "\uD83C\uDF55", "\uD83D\uDC51", "\uD83E\uDDB8")

/** Edit a profile: name, picture, color, PIN lock and kids mode. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ProfileEditor(state: ShiftState, profileId: String, onClose: () -> Unit) {
    val p = state.profiles.firstOrNull { it.id == profileId } ?: run { onClose(); return }
    var renaming by remember { mutableStateOf(false) }
    var settingPin by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    ShiftDialog(title = "Edit ${p.name}", onDismiss = onClose, width = 720.dp) { first ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Avatar(p, 72.dp)
            DialogButton("Rename", Modifier.weight(1f).focusRequesterIf(first, true)) { renaming = true }
        }
        Text("Picture", color = QuietText)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PROFILE_ICONS.forEach { icon ->
                Surface(
                    border = focusRing(shape = CircleShape),
                    glow = focusGlow(),
                    onClick = { state.updateProfile(p.copy(icon = icon)) },
                    shape = ClickableSurfaceDefaults.shape(shape = CircleShape),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
                ) { Avatar(p.copy(icon = icon), 48.dp) }
            }
        }
        Text("Color", color = QuietText)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AVATAR_COLORS.indices.forEach { c ->
                Surface(
                    border = focusRing(shape = CircleShape),
                    glow = focusGlow(),
                    onClick = { state.updateProfile(p.copy(color = c)) },
                    shape = ClickableSurfaceDefaults.shape(shape = CircleShape),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
                ) { Box(Modifier.size(40.dp).background(AVATAR_COLORS[c], CircleShape)) }
            }
        }
        Text("Parental controls", color = QuietText)
        DialogButton(if (state.hasPin) "Change parental PIN" else "Set a parental PIN") { state.withPin("Enter the current PIN") { settingPin = true } }
        DialogButton("Lock this profile with the PIN: ${if (p.locked) "On" else "Off"}") {
            if (!state.hasPin) settingPin = true else state.withPin("Enter the PIN to change this") { state.updateProfile(p.copy(locked = !p.locked)) }
        }
        DialogButton("Kids profile: ${if (p.kids) "On" else "Off"}") {
            if (!state.hasPin) settingPin = true else state.withPin("Enter the PIN to change this") { state.updateProfile(p.copy(kids = !p.kids)) }
        }
        Text("A kids profile needs the PIN to open settings, edit the home screen, close apps or change profiles; hidden apps stay hidden. A locked profile needs the PIN to switch to it.",
            color = QuietText, style = MaterialTheme.typography.labelMedium)
        if (state.hasPin) DialogButton("Remove the parental PIN") { state.withPin("Enter the PIN to remove it") { state.setPin(null); state.profiles.forEach { state.updateProfile(it.copy(locked = false, kids = false)) } } }
        if (state.profiles.size > 1) DialogButton("Remove this profile") { confirmRemove = true }
        DialogButton("Done") { onClose() }
    }
    if (renaming) NameDialog(title = "Rename profile", initial = p.name, onDone = { n -> renaming = false; if (n.isNotBlank()) state.updateProfile(p.copy(name = n.trim())) }, onDismiss = { renaming = false })
    if (settingPin) NewPinDialog(onDone = { pin -> settingPin = false; if (pin != null) state.setPin(pin) })
    if (confirmRemove) ShiftDialog(title = "Remove ${p.name}?", onDismiss = { confirmRemove = false }) { f ->
        Text("Its home screen layout goes with it. Apps and media stay.", color = QuietText)
        DialogButton("Remove", Modifier.focusRequesterIf(f, true)) {
            confirmRemove = false
            state.withPin("Enter the PIN to remove a profile", p.locked || p.kids) {
                if (state.activeProfileId != p.id) state.switchProfile(p.id)
                state.removeActiveProfile(); onClose()
            }
        }
        DialogButton("Cancel") { confirmRemove = false }
    }
}

/** A 4-digit PIN pad that works with the remote's arrows (and number keys, if it has them). */
@Composable
fun PinPad(title: String, message: String?, onEntered: (String) -> Unit, onDismiss: () -> Unit) {
    var digits by remember { mutableStateOf("") }
    fun press(d: String) {
        if (digits.length >= 4) return
        digits += d
        if (digits.length == 4) { val pin = digits; digits = ""; onEntered(pin) }
    }
    ShiftDialog(title = title, onDismiss = onDismiss, width = 460.dp) { first ->
        message?.let { Text(it, color = Accent) }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.align(Alignment.CenterHorizontally)) {
            repeat(4) { i -> Box(Modifier.size(22.dp).background(if (i < digits.length) Color.White else Color(0x44FFFFFF), CircleShape)) }
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.onPreviewKeyEvent { e ->
                val k = e.nativeKeyEvent.keyCode
                if (e.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN && k in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9) {
                    press((k - android.view.KeyEvent.KEYCODE_0).toString()); true
                } else false
            },
        ) {
            listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("\u232B", "0", "\u2715")).forEachIndexed { r, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEachIndexed { c, label ->
                        DialogButton(label, Modifier.weight(1f).focusRequesterIf(first, r == 0 && c == 0)) {
                            when (label) {
                                "\u232B" -> digits = digits.dropLast(1)
                                "\u2715" -> onDismiss()
                                else -> press(label)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Asks for the parental PIN, then runs the waiting action. */
@Composable
fun PinPrompt(state: ShiftState) {
    val prompt = state.pinPrompt ?: return
    var wrong by remember(prompt) { mutableStateOf(false) }
    PinPad(prompt.first, if (wrong) "That's not the PIN. Try again." else null, onEntered = { pin ->
        if (state.checkPin(pin)) { state.pinPrompt = null; prompt.second() } else wrong = true
    }, onDismiss = { state.pinPrompt = null })
}

/** Choose a new PIN: enter it twice. */
@Composable
fun NewPinDialog(onDone: (String?) -> Unit) {
    var firstPin by remember { mutableStateOf<String?>(null) }
    var mismatch by remember { mutableStateOf(false) }
    PinPad(
        if (firstPin == null) "Choose a 4-digit parental PIN" else "Enter it again",
        if (mismatch) "Those didn't match. Start again." else null,
        onEntered = { pin ->
            val f = firstPin
            if (f == null) { firstPin = pin; mismatch = false }
            else if (f == pin) onDone(pin)
            else { firstPin = null; mismatch = true }
        },
        onDismiss = { onDone(null) },
    )
}
