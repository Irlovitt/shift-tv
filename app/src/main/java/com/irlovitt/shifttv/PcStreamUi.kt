@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The "Stream from your PC" row: the paired PCs' games, plus Add a PC. */
@Composable
fun PcGamesRow() {
    val context = LocalContext.current
    var reload by remember { mutableIntStateOf(0) }
    var setupOpen by remember { mutableStateOf(false) }
    val hosts = remember(reload) { PcStream.hosts(context) }
    val apps by produceState<List<PcApp>?>(initialValue = null, reload) {
        value = withContext(Dispatchers.IO) { hosts.flatMap { h -> runCatching { PcStream.apps(context, h) }.getOrDefault(emptyList()) } }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp).height(1.dp).background(Color(0x33FFFFFF)))
        Text("Stream from your PC", style = MaterialTheme.typography.titleMedium, color = Color.White)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 40.dp)) {
            items(apps.orEmpty(), key = { "${it.host.address}/${it.id}" }) { app -> PcAppTile(app) { StreamActivity.start(context, app) } }
            item(key = "add") {
                PcTile(if (hosts.isEmpty()) "+  Add a PC" else "+  Add or manage PCs", null) { setupOpen = true }
            }
        }
        when {
            hosts.isEmpty() -> Text(
                "Play PC games on the TV. Install the free Sunshine app on your PC (lizardbyte.dev/sunshine), then choose Add a PC.",
                color = QuietText,
            )
            apps == null -> Text("Checking your PC…", color = QuietText)
            apps!!.isEmpty() -> Text("Couldn't reach ${hosts.joinToString { it.name }}. Make sure it's on and Sunshine is running.", color = QuietText)
        }
    }
    if (setupOpen) PcSetupDialog(onDone = { setupOpen = false; reload++ })
}

@Composable
private fun PcAppTile(app: PcApp, onClick: () -> Unit) {
    val context = LocalContext.current
    val art by produceState<ImageBitmap?>(initialValue = null, app) {
        value = withContext(Dispatchers.IO) { PcStream.boxArt(context, app) }
    }
    PcTile(app.name, art, onClick)
}

@Composable
private fun PcTile(label: String, art: ImageBitmap?, onClick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.width(135.dp)) {
        Surface(
            border = focusRing(RoundedCornerShape(8.dp)),
            glow = focusGlow(),
            onClick = onClick,
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
            colors = ClickableSurfaceDefaults.colors(containerColor = PanelColor, focusedContainerColor = PanelColor),
            modifier = Modifier.size(width = 135.dp, height = 180.dp),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                if (art != null) Image(art, contentDescription = label, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                else Text(label, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(10.dp))
            }
        }
        if (art != null) Text(label, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
    }
}

/** Finds PCs on the network, pairs one with a PIN, and lists paired PCs to forget. */
@Composable
private fun PcSetupDialog(onDone: () -> Unit) {
    val context = LocalContext.current
    val found = remember { mutableStateListOf<Pair<String, String>>() }
    var paired by remember { mutableStateOf(PcStream.hosts(context)) }
    var manual by remember { mutableStateOf(false) }
    var pairing by remember { mutableStateOf<Pair<String, String>?>(null) }

    DisposableEffect(Unit) {
        val stop = PcStream.discover(context) { name, address ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (found.none { it.second == address } && paired.none { it.address == address }) found += name to address
            }
        }
        onDispose { stop() }
    }

    val target = pairing
    if (target != null) {
        PairDialog(target.first, target.second) { ok -> pairing = null; if (ok) onDone() }
        return
    }
    if (manual) {
        NameDialog("PC's IP address (e.g. 192.168.8.50)", "", onDone = { addr -> manual = false; if (addr.isNotBlank()) pairing = addr.trim() to addr.trim() }, onDismiss = { manual = false })
        return
    }

    ShiftDialog(title = "Stream from your PC", onDismiss = onDone, width = 640.dp) { focus ->
        Text(
            "1. On your PC, install Sunshine (free, from lizardbyte.dev/sunshine) and open it once.\n" +
                "2. Pick your PC below. Steam games show up through Sunshine's Steam Big Picture entry.",
            color = QuietText,
        )
        if (found.isEmpty()) Text("Looking for PCs running Sunshine…", color = Color.White)
        found.forEachIndexed { i, (name, address) ->
            DialogButton("Pair with $name  ·  $address", Modifier.focusRequesterIf(focus, i == 0)) { pairing = name to address }
        }
        DialogButton("Enter the PC's address", Modifier.focusRequesterIf(focus, found.isEmpty())) { manual = true }
        paired.forEach { host ->
            DialogButton("Forget ${host.name}") {
                PcStream.forget(context, host)
                paired = PcStream.hosts(context)
            }
        }
        DialogButton("Done") { onDone() }
    }
}

/** Shows the PIN to type into Sunshine and waits for the PC to confirm. */
@Composable
private fun PairDialog(name: String, address: String, onFinished: (Boolean) -> Unit) {
    val context = LocalContext.current
    val pin = remember { PcStream.newPin() }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val result = withContext(Dispatchers.IO) { PcStream.pair(context, name, address, pin) }
        if (result == null) done = true else error = result
    }
    ShiftDialog(title = "Pair with $name", onDismiss = { onFinished(done) }, width = 600.dp) { focus ->
        when {
            done -> {
                Text("Paired. Your PC's games now appear in the Games tab.", color = Color.White)
                DialogButton("OK", Modifier.focusRequesterIf(focus, true)) { onFinished(true) }
            }
            error != null -> {
                Text(error!!, color = Color.White)
                DialogButton("OK", Modifier.focusRequesterIf(focus, true)) { onFinished(false) }
            }
            else -> {
                Text("On your PC, open Sunshine's page (https://localhost:47990), go to PIN, and enter:", color = QuietText)
                Text(pin, style = MaterialTheme.typography.displayMedium, color = Accent)
                Text("Name the device Shift TV. This screen updates by itself once the PC accepts.", color = QuietText)
                DialogButton("Cancel", Modifier.focusRequesterIf(focus, true)) { onFinished(false) }
            }
        }
    }
}
