package com.irlovitt.shifttv

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.os.Build
import android.provider.Settings
import android.view.InputDevice

enum class DeviceKind(val label: String) { Controller("Controller"), Remote("Remote"), Keyboard("Keyboard"), Audio("Audio"), Other("Device") }

/** A paired or found Bluetooth device, merged with what Android's input system knows about it. */
data class PairedDevice(
    val address: String,
    val name: String,
    val kind: DeviceKind,
    val connected: Boolean,
    val battery: Int?,
    val bonded: Boolean,
)

/** Reads and manages controllers and remotes. Bluetooth calls need BLUETOOTH_CONNECT on Android 12+. */
@SuppressLint("MissingPermission")
object Controllers {
    val permissions: Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN) else emptyArray()

    fun hasPermission(context: Context) = permissions.all {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    private fun adapter(context: Context) = context.getSystemService(BluetoothManager::class.java)?.adapter

    fun bluetoothOn(context: Context) = runCatching { adapter(context)?.isEnabled == true }.getOrDefault(false)

    /** Paired devices, connected ones first. Falls back to input devices only if Bluetooth isn't readable. */
    fun paired(context: Context): List<PairedDevice> {
        val inputs = inputDevices(context)
        val bonded = if (hasPermission(context)) runCatching { adapter(context)?.bondedDevices.orEmpty() }.getOrDefault(emptySet()) else emptySet()
        val list = bonded.map { d -> describe(d, bonded = true, inputs = inputs) }.toMutableList()
        // Wired or 2.4 GHz controllers that aren't Bluetooth still show up as input devices.
        inputs.filter { input -> list.none { it.name == input.name } }.forEach { input ->
            list += PairedDevice("input:${input.id}", input.name, kindOf(input), true, batteryOf(input), bonded = false)
        }
        return list.sortedWith(compareByDescending<PairedDevice> { it.connected }.thenBy { it.name.lowercase() })
    }

    fun describe(d: BluetoothDevice, bonded: Boolean, inputs: List<InputDevice> = emptyList()): PairedDevice {
        val name = runCatching { d.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: d.address
        val input = inputs.firstOrNull { it.name == name }
        val connected = input != null || hidden<Boolean>(d, "isConnected") == true
        // Prefer Bluetooth's own battery report; readings of 0-1% are how some remotes say "unknown".
        val battery = (hidden<Int>(d, "getBatteryLevel")?.takeIf { it in 2..100 }) ?: input?.let { batteryOf(it) }
        return PairedDevice(d.address, name, input?.let { kindOf(it) } ?: kindOf(d, name), connected, battery, bonded)
    }

    fun device(context: Context, address: String): BluetoothDevice? =
        runCatching { adapter(context)?.getRemoteDevice(address) }.getOrNull()

    fun startScan(context: Context) = runCatching { adapter(context)?.run { cancelDiscovery(); startDiscovery() } == true }.getOrDefault(false)
    fun stopScan(context: Context) { runCatching { adapter(context)?.cancelDiscovery() } }

    fun pair(context: Context, address: String): Boolean {
        stopScan(context)
        return runCatching { device(context, address)?.createBond() == true }.getOrDefault(false)
    }

    /** Unpairs a device. Uses Android's hidden removeBond, which Fire OS normally allows. */
    fun forget(context: Context, address: String): Boolean =
        device(context, address)?.let { hidden<Boolean>(it, "removeBond") } == true

    /** Fire TV's own controllers page, for anything Shift can't do (like Amazon remote pairing mode). */
    fun openSystemSettings(context: Context) {
        val tries = listOf(
            Intent("com.amazon.device.settings.action.CONTROLLERS_AND_BLUETOOTH"),
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        tries.firstOrNull { intent ->
            runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        }
    }

    private fun inputDevices(context: Context): List<InputDevice> {
        val im = context.getSystemService(InputManager::class.java) ?: return emptyList()
        return im.inputDeviceIds.toList().mapNotNull { im.getInputDevice(it) }
            .filter { !it.isVirtual && (Build.VERSION.SDK_INT < 29 || it.isExternal) }
            .distinctBy { it.descriptor }
    }

    private fun kindOf(input: InputDevice): DeviceKind {
        val s = input.sources
        fun has(src: Int) = s and src == src
        return when {
            has(InputDevice.SOURCE_GAMEPAD) || has(InputDevice.SOURCE_JOYSTICK) -> DeviceKind.Controller
            input.name.contains("remote", true) -> DeviceKind.Remote
            input.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC -> DeviceKind.Keyboard
            has(InputDevice.SOURCE_DPAD) -> DeviceKind.Remote
            else -> DeviceKind.Other
        }
    }

    private fun kindOf(d: BluetoothDevice, name: String): DeviceKind {
        if (name.contains("remote", true)) return DeviceKind.Remote
        val cls = runCatching { d.bluetoothClass }.getOrNull() ?: return DeviceKind.Other
        return when (cls.majorDeviceClass) {
            BluetoothClass.Device.Major.AUDIO_VIDEO -> DeviceKind.Audio
            BluetoothClass.Device.Major.PERIPHERAL -> when {
                cls.deviceClass and 0x40 != 0 -> DeviceKind.Keyboard // keyboard bit
                cls.deviceClass and 0x0C == 0x08 -> DeviceKind.Controller // gamepad
                cls.deviceClass and 0x0C == 0x0C -> DeviceKind.Remote // remote control
                else -> DeviceKind.Controller
            }
            else -> DeviceKind.Other
        }
    }

    private fun batteryOf(input: InputDevice): Int? {
        if (Build.VERSION.SDK_INT < 31) return null
        val b = runCatching { input.batteryState }.getOrNull() ?: return null
        if (!b.isPresent || b.capacity.isNaN() || b.capacity < 0f) return null
        // Some devices report 0-1, others 0-100; anything at or below 1% is treated as not reported.
        val pct = if (b.capacity > 1f) b.capacity.toInt() else (b.capacity * 100).toInt()
        return pct.takeIf { it in 2..100 }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> hidden(d: BluetoothDevice, method: String): T? =
        runCatching { d.javaClass.getMethod(method).invoke(d) as T }.getOrNull()
}
