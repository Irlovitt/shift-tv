package com.irlovitt.shifttv

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What Shift keeps on the TV (lists, guides, artwork), by area, with sizes, and settings for
 * how long guides are kept and how much artwork is kept. Clearing makes Shift fetch fresh copies.
 */
object DataStore {
    /** One kind of saved data: where it lives and how to clear it. */
    class Item(val label: String, val detail: String, val files: (Context) -> List<File>, val extra: (Context) -> Unit = {})

    private fun cache(c: Context, dir: String) = File(c.cacheDir, dir)
    private fun files(c: Context, dir: String) = File(c.filesDir, dir)
    private fun freeTv(c: Context, pred: (String) -> Boolean) = cache(c, "freetv").listFiles()?.filter { pred(it.name) }.orEmpty()
    private fun prefs(c: Context) = c.getSharedPreferences("shifttv", Context.MODE_PRIVATE)

    val tv = listOf(
        Item("Free channel lists", "Pluto TV, Samsung TV Plus and others; fetched again when cleared", { c -> freeTv(c) { it.endsWith(".m3u") || it.endsWith(".tvgurl") } }),
        Item("Program guides", "What's on and next for free channels", { c -> freeTv(c) { it.endsWith(".xml") || it.contains("guide") } }),
        Item("Channel and station logos", "Pictures in the guide and Music", { c -> freeTv(c) { it.startsWith("logo_") } }),
        Item("Hidden channels", "Channels hidden for a day after failing to play", { emptyList() }, { c -> FreeTv.clearDead(c) }),
    )
    val music = listOf(
        Item("Radio station lists", "SomaFM and Radio Browser", { c -> listOf(cache(c, "radio")) }),
        Item("Network share indexes", "The song lists of your network shares; re-read from the share", { c -> listOf(cache(c, "musicshares")) }),
    )
    val games = listOf(
        Item("Box art", "Game pictures from libretro and Wikipedia", { c -> listOf(cache(c, "boxart"), cache(c, "thumbindex")) }),
        Item("Game descriptions", "Names, years and descriptions from Wikipedia", { c -> listOf(files(c, "meta")) }),
        Item("PC game art", "Pictures from your streaming PC", { c -> listOf(cache(c, "pcart")) }),
        Item("Unpacked games", "Zipped games unpacked for play", { c -> listOf(cache(c, "rom"), File(c.cacheDir, "download.zip")) }),
    )
    val other = listOf(
        Item("Downloaded installers", "Shift TV updates and app installs", { c -> c.cacheDir.listFiles()?.filter { it.name.endsWith(".apk") }.orEmpty() }),
    )

    fun size(c: Context, item: Item): Long = item.files(c).sumOf { f -> if (f.isDirectory) f.walkBottomUp().filter { it.isFile }.sumOf { it.length() } else f.length() }

    fun clear(c: Context, item: Item) {
        item.files(c).forEach { if (it.isDirectory) it.deleteRecursively() else it.delete() }
        item.extra(c)
    }

    // Settings
    fun guideHours(c: Context) = prefs(c).getInt("guide_hours", 3)
    fun setGuideHours(c: Context, h: Int) = prefs(c).edit().putInt("guide_hours", h).apply()
    fun artLimitMb(c: Context) = prefs(c).getInt("art_limit_mb", 300)
    fun setArtLimitMb(c: Context, mb: Int) = prefs(c).edit().putInt("art_limit_mb", mb).apply()

    /** Keeps artwork under the chosen size by removing the pictures used longest ago. Call off the main thread. */
    fun trimArtwork(c: Context) {
        val all = (freeTv(c) { it.startsWith("logo_") } +
            listOf(cache(c, "boxart"), cache(c, "pcart")).flatMap { it.listFiles()?.toList().orEmpty() }).filter { it.isFile }
        var total = all.sumOf { it.length() }
        val limit = artLimitMb(c) * 1024L * 1024L
        for (f in all.sortedBy { it.lastModified() }) {
            if (total <= limit) break
            total -= f.length(); f.delete()
        }
    }
}

/** Quick panel → Data and storage. */
@Composable
fun DataScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    BackHandler { onClose() }
    var version by remember { mutableIntStateOf(0) }
    var guideHours by remember { mutableIntStateOf(DataStore.guideHours(context)) }
    var artMb by remember { mutableIntStateOf(DataStore.artLimitMb(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().trapFocus().background(Color(0xF7101418)).padding(horizontal = 64.dp, vertical = 32.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Data and storage", style = MaterialTheme.typography.displaySmall, color = Color.White, modifier = Modifier.weight(1f))
                DialogButton("Done", Modifier.width(140.dp).focusRequesterIf(first, true)) { onClose() }
            }
            Text("Shift TV saves lists, guides and pictures so tabs open quickly. Clearing one makes Shift TV fetch a fresh copy next time; useful when something looks out of date or wrong. Your settings, favorites, saves and paired devices are never touched here.", color = QuietText)

            Section("Live TV", DataStore.tv, version) { version++; message = it }
            Section("Music", DataStore.music, version) { version++; message = it }
            Section("Games", DataStore.games, version) { version++; message = it }
            Section("Shift TV", DataStore.other, version) { version++; message = it }
            DialogButton("Emulators: manage downloaded emulators from the Games tab → Emulators") { message = "Open the Games tab and choose Emulators to remove downloaded emulators. Your game saves are kept." }

            Text("Settings", color = Accent, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
            DialogButton("Refresh free channel guides every: $guideHours hours") {
                guideHours = when (guideHours) { 1 -> 3; 3 -> 6; 6 -> 12; else -> 1 }
                DataStore.setGuideHours(context, guideHours)
            }
            DialogButton("Keep up to $artMb MB of pictures (oldest removed first)") {
                artMb = when (artMb) { 100 -> 300; 300 -> 600; 600 -> 1000; else -> 100 }
                DataStore.setArtLimitMb(context, artMb)
            }
            DialogButton("Clear everything above") {
                (DataStore.tv + DataStore.music + DataStore.games + DataStore.other).forEach { DataStore.clear(context, it) }
                version++; message = "Cleared. Tabs fetch fresh copies the next time they open."
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    message?.let { m ->
        ShiftDialog(title = "Data and storage", onDismiss = { message = null }) { focus ->
            Text(m, color = Color.White)
            DialogButton("OK", Modifier.focusRequesterIf(focus, true)) { message = null }
        }
    }
}

@Composable
private fun Section(title: String, items: List<DataStore.Item>, version: Int, onCleared: (String) -> Unit) {
    val context = LocalContext.current
    Text(title, color = Accent, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
    items.forEach { item ->
        val size by produceState(-1L, version) { value = withContext(Dispatchers.IO) { DataStore.size(context, item) } }
        DialogButton("${item.label}  ·  ${if (size < 0) "…" else formatBytes(size)}  ·  Clear") {
            DataStore.clear(context, item)
            onCleared("${item.label} cleared. ${item.detail}.")
        }
    }
}
