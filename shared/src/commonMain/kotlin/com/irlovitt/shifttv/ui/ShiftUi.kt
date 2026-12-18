package com.irlovitt.shifttv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Shift's colors, the same on every platform. */
object ShiftColors {
    val Accent = Color(0xFF4F8CFF)
    val Background = Color(0xFF101418)
    val Panel = Color(0xFF1B222A)
    val PanelFocused = Color(0xFF2B3A4E)
    val Quiet = Color(0xFF9AA6B2)
}

/** Text in Shift's style. */
@Composable
fun ShiftText(text: String, modifier: Modifier = Modifier, color: Color = Color.White, size: Int = 18, bold: Boolean = false, maxLines: Int = Int.MAX_VALUE) =
    BasicText(text, modifier, style = TextStyle(color = color, fontSize = size.sp, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal),
        maxLines = maxLines, overflow = TextOverflow.Ellipsis)

/**
 * The one selectable thing in Shift: a tile with the highlight (white ring, soft blue glow, slight
 * growth). OK/Enter/Space/the D-pad center choose it.
 */
@Composable
fun ShiftTile(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onFocus: () -> Unit = {},
    onClick: () -> Unit,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier
            .scale(if (focused) 1.05f else 1f)
            .then(if (focused) Modifier.shadow(12.dp, shape, ambientColor = ShiftColors.Accent, spotColor = ShiftColors.Accent) else Modifier)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
            .onKeyEvent { e ->
                if (enabled && e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter || e.key == Key.Spacebar || e.key == Key.DirectionCenter)) {
                    onClick(); true
                } else false
            }
            .focusable()
            .background(if (focused) ShiftColors.PanelFocused else ShiftColors.Panel, shape)
            .then(if (focused) Modifier.border(3.dp, Color.White, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) { content(focused) }
}

/** A rounded button with a label. */
@Composable
fun ShiftButton(label: String, modifier: Modifier = Modifier, selected: Boolean = false, enabled: Boolean = true, onFocus: () -> Unit = {}, onClick: () -> Unit) =
    ShiftTile(modifier.height(44.dp).widthIn(min = 110.dp), enabled = enabled, onFocus = onFocus, onClick = onClick) { focused ->
        ShiftText(label, Modifier.padding(horizontal = 20.dp), color = when { !enabled -> ShiftColors.Quiet.copy(alpha = 0.6f); selected || focused -> Color.White; else -> ShiftColors.Quiet }, maxLines = 1)
    }

/** A row heading. */
@Composable
fun ShiftRowTitle(text: String) = ShiftText(text, Modifier.padding(top = 8.dp, bottom = 10.dp), size = 22, bold = true)
