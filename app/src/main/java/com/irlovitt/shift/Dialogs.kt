@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shift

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
    Button(onClick = onClick, modifier = modifier.fillMaxWidth()) {
        Text(label)
    }
}

/** Asks for a short name with the TV's on-screen keyboard. */
@Composable
fun NameDialog(title: String, initial: String, onDone: (String) -> Unit, onDismiss: () -> Unit) {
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
                onValueChange = { text = it.take(30) },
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
