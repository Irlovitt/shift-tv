@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pick one or more apps and close them to free memory. */
@Composable
fun CloseAppsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reloadKey by remember { mutableIntStateOf(0) }
    val apps by produceState<List<ClosableApp>?>(initialValue = null, reloadKey) {
        value = withContext(Dispatchers.IO) { AppCloser.list(context) }
    }
    val usageAccess = remember { AppCloser.hasUsageAccess(context) }
    val totalKb = remember { AppCloser.totalMemoryKb(context) }
    val memory by produceState<Map<String, Long>?>(initialValue = null, reloadKey) {
        value = withContext(Dispatchers.IO) { AppCloser.memoryByPackage(context) }
    }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var closing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }

    ShiftDialog(title = "Close apps", onDismiss = onDismiss, width = 720.dp) { first ->
        Text(
            if (usageAccess) "Apps used in the last 12 hours, most recent first." else "All apps. Grant usage access over ADB to list only recently used apps.",
            color = QuietText,
            style = MaterialTheme.typography.bodySmall,
        )
        result?.let { Text(it, color = Color.White) }
        if (memory == null && SelfSetup.isSetUp(context).not()) {
            Text("To see each app's memory, run Set up Shift TV's permissions in the quick panel.", color = QuietText, style = MaterialTheme.typography.bodySmall)
        }

        val list = apps
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.height(340.dp).verticalScroll(rememberScrollState()),
        ) {
            when {
                list == null -> Text("Loading…", color = QuietText)
                list.isEmpty() -> Text("No recently used apps.", color = QuietText)
                else -> list.forEachIndexed { index, item ->
                    val pkg = item.app.packageName
                    AppCheckRow(
                        item = item,
                        checked = pkg in selected,
                        memoryKb = memory?.let { it[pkg] ?: 0L },
                        totalKb = totalKb,
                        modifier = Modifier.focusRequesterIf(first, index == 0),
                    ) {
                        selected = if (pkg in selected) selected - pkg else selected + pkg
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            val all = list?.map { it.app.packageName }?.toSet().orEmpty()
            DialogButton(
                if (all.isNotEmpty() && selected.containsAll(all)) "Clear" else "Select all",
                Modifier.weight(1f).focusRequesterIf(first, list.isNullOrEmpty()),
            ) {
                selected = if (selected.containsAll(all)) emptySet() else all
            }
            DialogButton(
                when {
                    closing -> "Closing…"
                    selected.isEmpty() -> "Close"
                    else -> "Close ${selected.size}"
                },
                Modifier.weight(1f),
            ) {
                if (selected.isEmpty() || closing) return@DialogButton
                closing = true
                val toClose = selected
                scope.launch {
                    val freed = withContext(Dispatchers.IO) { AppCloser.close(context, toClose) }
                    val count = toClose.size
                    result = "Closed $count app${if (count == 1) "" else "s"}" + if (freed > 0) " · freed about $freed MB" else ""
                    selected = emptySet()
                    closing = false
                    reloadKey++
                }
            }
            DialogButton("Done", Modifier.weight(1f), onClick = onDismiss)
        }
    }
}

@Composable
private fun AppCheckRow(
    item: ClosableApp,
    checked: Boolean,
    memoryKb: Long?,
    totalKb: Long,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
) {
    Surface(
        border = focusRing(shape = RoundedCornerShape(10.dp)),
        glow = focusGlow(),
        onClick = onToggle,
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(10.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF242C35))
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(if (checked) "☑" else "☐", color = if (checked) Color(0xFF4F8CFF) else QuietText, style = MaterialTheme.typography.titleLarge)
            Box(modifier = Modifier.size(width = 64.dp, height = 36.dp)) {
                item.app.art?.let {
                    Image(bitmap = it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.size(width = 64.dp, height = 36.dp))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(item.app.label, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                item.lastUsedMs?.let {
                    Text(
                        "Used " + DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
                        color = QuietText,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (memoryKb != null) MemoryBar(memoryKb, totalKb)
        }
    }
}

/** Memory used by one app: MB, share of the TV's memory, and a bar (amber over 10%, red over 20%). */
@Composable
private fun MemoryBar(kb: Long, totalKb: Long) {
    val fraction = if (totalKb > 0) (kb.toFloat() / totalKb).coerceIn(0f, 1f) else 0f
    val color = when {
        fraction >= 0.20f -> Color(0xFFE5534B)
        fraction >= 0.10f -> Color(0xFFE5A54B)
        else -> Color(0xFF4F8CFF)
    }
    Column(horizontalAlignment = Alignment.End, modifier = Modifier.width(150.dp)) {
        Text(
            if (kb == 0L) "Not running" else "${kb / 1024} MB \u00b7 ${(fraction * 100).toInt().coerceAtLeast(1)}%",
            color = if (kb == 0L) QuietText else Color.White,
            style = MaterialTheme.typography.bodySmall,
        )
        Box(Modifier.padding(top = 4.dp).width(150.dp).height(6.dp).background(Color(0xFF3A4550), RoundedCornerShape(3.dp))) {
            if (kb > 0) Box(Modifier.width(150.dp * fraction.coerceAtLeast(0.02f)).height(6.dp).background(color, RoundedCornerShape(3.dp)))
        }
    }
}
