package com.irlovitt.shifttv

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Full-screen page for game controllers, remotes, keyboards and Bluetooth audio. */
@Composable
fun ControllersScreen(state: ShiftState) {
    val context = LocalContext.current
    val first = remember { FocusRequester() }
    var scanning by remember { mutableStateOf(false) }
    BackHandler { if (scanning) { Controllers.stopScan(context); scanning = false } else state.controllersOpen = false; state.panelOpen = true }

    var granted by remember { mutableStateOf(Controllers.hasPermission(context)) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = Controllers.hasPermission(context)
    }
    LaunchedEffect(Unit) { if (!granted && Controllers.permissions.isNotEmpty()) askPermission.launch(Controllers.permissions) }

    var reload by remember { mutableIntStateOf(0) }
    val paired by produceState(initialValue = emptyList<PairedDevice>(), granted, reload) {
        while (true) {
            value = withContext(Dispatchers.IO) { runCatching { Controllers.paired(context) }.getOrDefault(emptyList()) }
            delay(3_000)
        }
    }
    var message by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<PairedDevice?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .trapFocus()
            .background(Color(0xF7101418))
            .padding(horizontal = 64.dp, vertical = 32.dp),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        ) {
            Text("Controllers and remotes", style = MaterialTheme.typography.displaySmall, color = Color.White)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DialogButton("+  Pair a controller", Modifier.width(260.dp).focusRequesterIf(first, true)) {
                    if (!granted) askPermission.launch(Controllers.permissions)
                    else if (!Controllers.bluetoothOn(context)) message = "Bluetooth is off. Turn it on in Fire TV settings."
                    else scanning = true
                }
                DialogButton("Fire TV controller settings", Modifier.width(300.dp)) { Controllers.openSystemSettings(context) }
                DialogButton("Done", Modifier.width(140.dp)) { state.controllersOpen = false; state.panelOpen = true }
            }
            if (!granted) {
                Text("Shift TV needs the Nearby devices permission to list Bluetooth devices. Choose Pair a controller to allow it.", color = QuietText)
            }
            Heading("Paired")
            if (paired.isEmpty()) Text("Nothing paired yet.", color = QuietText)
            paired.forEach { device ->
                DialogButton(deviceLine(device)) { selected = device }
            }
            Text(
                "To pair an Amazon remote, hold its Home button for 10 seconds. For a game controller, put it in pairing mode " +
                    "(Xbox: hold the pair button on top; PlayStation: hold Share + PS; Switch Pro: hold the sync button), then choose Pair a controller.",
                color = QuietText,
            )
        }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    if (scanning) {
        PairDialog(
            onPair = { address, name ->
                scanning = false
                message = if (Controllers.pair(context, address)) "Pairing with $name. Accept any code it shows." else "Couldn't pair with $name. Try again, or use Fire TV controller settings."
                reload++
            },
            onDismiss = { Controllers.stopScan(context); scanning = false },
        )
    }

    selected?.let { device ->
        val close = { selected = null }
        ShiftDialog(title = device.name, onDismiss = close) { focus ->
            Text(
                listOfNotNull(device.kind.label, if (device.connected) "Connected" else "Not connected", device.battery?.let { "Battery $it%" }).joinToString(" · "),
                color = QuietText,
            )
            if (device.bonded) {
                val warn = device.kind == DeviceKind.Remote
                DialogButton(if (warn) "Forget (you'll need to re-pair it)" else "Forget this device", Modifier.focusRequesterIf(focus, true)) {
                    close()
                    message = if (Controllers.forget(context, device.address)) "${device.name} was removed." else "Fire TV didn't let Shift TV remove it. Use Fire TV controller settings."
                    reload++
                }
            }
            DialogButton("Close", Modifier.focusRequesterIf(focus, !device.bonded)) { close() }
        }
    }

    message?.let { text ->
        ShiftDialog(title = "Controllers", onDismiss = { message = null }) { focus ->
            Text(text, color = Color.White)
            DialogButton("OK", Modifier.focusRequesterIf(focus, true)) { message = null }
        }
    }
}

/** Searches for nearby Bluetooth devices in pairing mode and lists them as they're found. */
@Composable
private fun PairDialog(onPair: (String, String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val found = remember { mutableStateListOf<PairedDevice>() }
    var searching by remember { mutableStateOf(true) }

    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.action) {
                    BluetoothDevice.ACTION_FOUND -> {
                        @Suppress("DEPRECATION")
                        val d = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                        val info = Controllers.describe(d, bonded = false)
                        if (info.name != info.address && found.none { it.address == info.address }) found += info
                    }
                    android.bluetooth.BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> searching = false
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(android.bluetooth.BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        if (!Controllers.startScan(context)) searching = false
        onDispose {
            Controllers.stopScan(context)
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    ShiftDialog(title = "Pair a controller", onDismiss = onDismiss, width = 520.dp) { focus ->
        Text(
            if (searching) "Searching… Put your controller in pairing mode." else if (found.isEmpty()) "Nothing found. Check pairing mode and search again." else "Choose your device.",
            color = QuietText,
        )
        found.forEachIndexed { i, d ->
            DialogButton("${d.kind.label}: ${d.name}", Modifier.focusRequesterIf(focus, i == 0)) { onPair(d.address, d.name) }
        }
        if (!searching) {
            DialogButton("Search again", Modifier.focusRequesterIf(focus, found.isEmpty())) {
                searching = Controllers.startScan(context)
            }
        }
        DialogButton("Cancel", Modifier.focusRequesterIf(focus, searching && found.isEmpty())) { onDismiss() }
    }
}

private fun deviceLine(d: PairedDevice): String =
    listOfNotNull(
        "${d.kind.label}: ${d.name}",
        if (d.connected) "connected" else "not connected",
        d.battery?.let { "battery $it%" },
    ).joinToString("  ·  ")

@Composable
private fun Heading(text: String) {
    Text(text, color = QuietText, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
}
