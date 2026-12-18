@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

val PanelColor = Color(0xFF1B222A)
val QuietText = Color(0xFFB8C2CC)

/** A centered TV dialog whose first button takes focus. */
@Composable
fun ShiftDialog(
    title: String,
    onDismiss: () -> Unit,
    width: Dp = 420.dp,
    content: @Composable ColumnScope.(FocusRequester) -> Unit,
) {
    val first = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .width(width)
                .heightIn(max = 600.dp)
                .background(PanelColor, RoundedCornerShape(16.dp))
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(24.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White)
            content(first)
        }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    }
}

fun Modifier.focusRequesterIf(requester: FocusRequester, condition: Boolean): Modifier =
    if (condition) this.focusRequester(requester) else this

@Composable
fun DialogButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = modifier.fillMaxWidth(), border = buttonRing(), glow = buttonGlow()) {
        Text(label)
    }
}

/** A full-width dialog button with a second, smaller line under its label. */
@Composable
fun DetailButton(label: String, detail: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = modifier.fillMaxWidth(), border = buttonRing(), glow = buttonGlow()) {
        androidx.compose.foundation.layout.Column(Modifier.padding(vertical = 2.dp)) {
            Text(label)
            Text(detail, style = androidx.tv.material3.MaterialTheme.typography.bodySmall, modifier = Modifier.alpha(0.75f))
        }
    }
}

/** Asks for a short name with the TV's on-screen keyboard. */
@Composable
fun NameDialog(title: String, initial: String, onDone: (String) -> Unit, onDismiss: () -> Unit, maxLength: Int = 30, secret: Boolean = false) {
    var text by remember { mutableStateOf(initial) }
    ShiftDialog(title = title, onDismiss = onDismiss) { first ->
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, QuietText, RoundedCornerShape(8.dp))
                .padding(12.dp)
        ) {
            BasicTextField(
                value = text,
                onValueChange = { text = it.take(maxLength) },
                visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 20.sp),
                cursorBrush = SolidColor(Color.White),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(first),
            )
        }
        DialogButton("Save") { onDone(text) }
        DialogButton("Cancel", onClick = onDismiss)
    }
}

/**
 * Keeps remote focus inside an overlay (quick panel, full-screen pages) so pressing past its edge
 * can't move the selection onto the screen hidden behind it.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun Modifier.trapFocus(): Modifier = this
    .focusProperties { exit = { androidx.compose.ui.focus.FocusRequester.Cancel } }
    .focusGroup()

/** The highlight on whatever the remote is on: a white ring and a soft blue glow, so it's easy to spot. */
@OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)
@Composable
fun focusRing(shape: androidx.compose.ui.graphics.Shape) = androidx.tv.material3.ClickableSurfaceDefaults.border(
    focusedBorder = androidx.tv.material3.Border(
        border = androidx.compose.foundation.BorderStroke(3.dp, Color.White),
        inset = 0.dp,
        shape = shape,
    ),
)

@OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)
@Composable
fun focusGlow() = androidx.tv.material3.ClickableSurfaceDefaults.glow(
    focusedGlow = androidx.tv.material3.Glow(elevationColor = Accent.copy(alpha = 0.7f), elevation = 12.dp),
)

@OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)
@Composable
fun buttonRing() = androidx.tv.material3.ButtonDefaults.border(
    focusedBorder = androidx.tv.material3.Border(androidx.compose.foundation.BorderStroke(3.dp, Accent), inset = 0.dp, shape = androidx.compose.foundation.shape.CircleShape),
)

@OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)
@Composable
fun buttonGlow() = androidx.tv.material3.ButtonDefaults.glow(
    focusedGlow = androidx.tv.material3.Glow(elevationColor = Accent.copy(alpha = 0.7f), elevation = 12.dp),
)

/** Scrolls a list so the row holding the focus sits at the top, instead of leaving the row above half cut off. */
@Composable
fun Modifier.snapRowOnFocus(state: androidx.compose.foundation.lazy.LazyListState, key: Any): Modifier {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    return this.onFocusChanged { f ->
        if (f.hasFocus) scope.launch {
            state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.let { if (it.offset != 0) state.animateScrollToItem(it.index) }
        }
    }
}

/**
 * How lists scroll to follow the highlight: keep it clear of the top edge (so a row's title shows)
 * and the bottom edge, and move as little as possible otherwise.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ShiftScrolling(content: @Composable () -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val spec = remember(density) {
        val lead = with(density) { 72.dp.toPx() }
        val trail = with(density) { 40.dp.toPx() }
        object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                val room = containerSize - lead - trail
                return when {
                    size > room -> offset - lead
                    offset < lead -> offset - lead
                    offset + size > containerSize - trail -> offset + size - (containerSize - trail)
                    else -> 0f
                }
            }
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides spec) { content() }
}
