package com.irlovitt.shifttv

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
        const val ACTION_STOP = "com.irlovitt.shifttv.firewall.STOP"
        const val ACTION_APPLY = "com.irlovitt.shifttv.firewall.APPLY"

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

/** A background service the firewall can list: a package with no app icon, and what it does. */
data class FirewallService(val packageName: String, val label: String, val essential: String?, val description: String)

object FirewallServices {
    /**
     * What Fire TV needs to keep working: these are never blocked (the same set Shift TV never
     * disables). Each prefix has what it's needed for.
     */
    private val ESSENTIAL = listOf(
        "com.amazon.tv.launcher" to "the Amazon home screen",
        "com.amazon.tv.settings" to "Fire TV settings",
        "com.amazon.tv.ime" to "the keyboard",
        "com.amazon.tv.keyboard" to "the keyboard",
        "com.amazon.venezia" to "the Appstore",
        "com.amazon.device.software.ota" to "Fire TV updates",
        "com.amazon.identity.auth" to "Amazon sign-in",
        "com.amazon.tv.oobe" to "setup",
        "com.amazon.tv.livetv" to "Live TV",
        "com.amazon.tv.inputpreference" to "HDMI inputs",
        "com.amazon.whisperplay" to "casting",
        "com.ivona.tts" to "voice and the screen reader",
        "com.android.bluetooth" to "Bluetooth",
        "com.android.providers" to "Android itself",
        "com.android.systemui" to "Android itself",
    )

    /**
     * What well-known Fire TV services do. Only ones whose job is clear are described; others get
     * a general description from what they belong to (describe()).
     */
    private val KNOWN = listOf(
        "com.amazon.device.metrics" to "Sends usage and diagnostic data to Amazon",
        "com.amazon.client.metrics" to "Collects app usage data for Amazon",
        "com.amazon.device.crashmanager" to "Sends crash reports to Amazon",
        "com.amazon.dp.logger" to "Records device logs for Amazon",
        "com.amazon.advertisingidsettings" to "Your advertising ID, used for targeted ads",
        "com.amazon.kso" to "Sponsored content and ads on Amazon's home screen",
        "com.amazon.vizzini" to "Alexa voice on the TV",
        "com.amazon.alexa.externalmediaplayer" to "Lets Alexa control what's playing",
        "com.amazon.bueller.photos" to "Amazon Photos",
        "com.amazon.device.messaging" to "Amazon's push messages for apps",
        "com.amazon.hedwig" to "Amazon's push messages and notifications",
        "com.amazon.tcomm" to "Keeps a connection to Amazon's servers for remote commands",
        "com.amazon.device.sync" to "Syncs settings with your Amazon account",
        "com.amazon.wifilocker" to "Saves Wi-Fi passwords to your Amazon account",
        "com.amazon.tv.forcedotaupdater" to "Forces Fire OS updates to install",
        "com.amazon.tv.parentalcontrols" to "Fire TV's own parental controls",
        "com.amazon.tv.legal.notices" to "Legal notices",
    )

    /** What a service does, or what it belongs to. */
    private fun describe(pkg: String, essential: String?, owners: List<TvApp>): String {
        KNOWN.firstOrNull { pkg.startsWith(it.first) }?.let { return it.second }
        if (essential != null) return "Needed for $essential"
        // A background part of an app you have: shares the start of its package name.
        // (Under its own package name, or its parent's when that's specific enough: com.x.app.tv →
        // com.x.app.*. Never just "com.amazon.", which every Amazon service shares.)
        owners.firstOrNull { app ->
            val parts = app.packageName.split('.')
            val root = if (parts.size >= 4) parts.dropLast(1) else parts
            pkg != app.packageName && pkg.startsWith(root.joinToString(".") + ".")
        }?.let { return "Background part of ${it.label}" }
        return when {
            pkg.startsWith("com.amazon.") -> "Part of Fire OS (Amazon)"
            pkg.startsWith("com.android.") || pkg == "android" -> "Part of Android"
            pkg.startsWith("com.google.") -> "A Google service"
            pkg.startsWith("com.mediatek.") || pkg.startsWith("com.mstar.") || pkg.startsWith("com.realtek.") -> "Part of the TV's chip software"
            else -> "Installed without an icon"
        }
    }

    /** Why a package can't be blocked, or null if it can. */
    fun essential(context: Context, pkg: String, uid: Int): String? {
        if (pkg == context.packageName) return "Shift TV"
        // Core parts of Android share one identity: blocking one would block them all.
        if (uid < android.os.Process.FIRST_APPLICATION_UID) return "Android itself"
        return ESSENTIAL.firstOrNull { pkg.startsWith(it.first) }?.second
    }

    /** Installed packages without an app icon, by name. */
    fun list(context: Context): List<FirewallService> {
        val pm = context.packageManager
        val apps = InstalledApps.load(context)
        val withIcons = apps.map { it.packageName }.toSet()
        return pm.getInstalledApplications(0)
            .filter { it.packageName !in withIcons }
            .map { info ->
                val essential = essential(context, info.packageName, info.uid)
                FirewallService(
                    info.packageName,
                    runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName).ifBlank { info.packageName },
                    essential,
                    describe(info.packageName, essential, apps),
                )
            }
            .sortedBy { it.label.lowercase() }
    }
}
