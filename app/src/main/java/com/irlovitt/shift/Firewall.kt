package com.irlovitt.shift

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import java.io.FileInputStream

/**
 * Blocks internet access for chosen apps.
 *
 * Uses Android's VPN feature locally: only the blocked apps are routed into a tunnel that goes
 * nowhere, so their traffic is dropped on the TV. Every other app's traffic is untouched and
 * nothing is sent anywhere. Android shows a one-time consent prompt before the first use.
 */
class FirewallVpnService : VpnService() {
    private var tunnel: ParcelFileDescriptor? = null
    private var drain: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopTunnel()
            stopSelf()
            return START_NOT_STICKY
        }
        startTunnel(Store(this).blockedApps())
        return START_STICKY
    }

    private fun startTunnel(blocked: Set<String>) {
        stopTunnel()
        if (blocked.isEmpty()) {
            stopSelf()
            return
        }
        val builder = Builder()
            .setSession("Shift TV firewall")
            .addAddress("10.215.173.1", 32)
            .addRoute("0.0.0.0", 0)
            .addAddress("fd00:5:5:5::1", 128)
            .addRoute("::", 0)
        var added = 0
        blocked.filter { it != packageName }.forEach { pkg ->
            if (runCatching { builder.addAllowedApplication(pkg) }.isSuccess) added++
        }
        // With no allowed apps a VPN would capture every app, so never start it empty.
        if (added == 0) {
            stopSelf()
            return
        }
        val fd = runCatching { builder.establish() }.getOrNull() ?: run { stopSelf(); return }
        tunnel = fd
        drain = Thread {
            val input = FileInputStream(fd.fileDescriptor)
            val buffer = ByteArray(32 * 1024)
            try {
                while (!Thread.currentThread().isInterrupted) {
                    if (input.read(buffer) < 0) break
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }
    }

    private fun stopTunnel() {
        drain?.interrupt()
        drain = null
        runCatching { tunnel?.close() }
        tunnel = null
    }

    override fun onRevoke() {
        stopTunnel()
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.irlovitt.shift.firewall.STOP"
        const val ACTION_APPLY = "com.irlovitt.shift.firewall.APPLY"

        /** Starts, updates or stops the firewall to match the saved blocked list. */
        fun apply(context: Context) {
            val blocked = Store(context).blockedApps()
            val intent = Intent(context, FirewallVpnService::class.java)
                .setAction(if (blocked.isEmpty()) ACTION_STOP else ACTION_APPLY)
            runCatching { context.startService(intent) }
        }
    }
}

/**
 * Turns the firewall back on when the TV starts, and after Shift updates, so blocked apps stay
 * blocked without opening Shift first. Android only allows this once the one-time VPN consent
 * has been given, which is the case whenever anything was blocked.
 */
class FirewallBootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Store(context).blockedApps().isEmpty()) return
        if (VpnService.prepare(context) != null) return
        FirewallVpnService.apply(context)
    }
}
