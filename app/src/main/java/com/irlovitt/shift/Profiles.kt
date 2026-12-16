@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shift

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
            text = profile.name.take(1).uppercase(),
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
                            onClick = { state.switchProfile(profile.id) },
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
