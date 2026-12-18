package com.irlovitt.shifttv

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.provider.Settings
import android.widget.Toast

/** The TV's built-in antenna tuner, reached through Android's TV input framework. */
object Antenna {
    private const val PREF = "antenna_input"

    private fun inputs(context: Context): List<TvInputInfo> {
        val tim = context.getSystemService(TvInputManager::class.java) ?: return emptyList()
        return runCatching { tim.tvInputList }.getOrDefault(emptyList()).filter { !it.isPassthroughInput }
    }

    private fun isSystem(context: Context, input: TvInputInfo) = runCatching {
        val flags = context.packageManager.getApplicationInfo(input.serviceInfo.packageName, 0).flags
        flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    }.getOrDefault(false)

    private fun label(context: Context, input: TvInputInfo) =
        runCatching { input.loadLabel(context).toString() }.getOrDefault(input.id)

    /** Hidden Android flag for inputs backed by the TV's own hardware (the real tuner). */
    private fun isHardware(input: TvInputInfo) =
        runCatching { input.javaClass.getMethod("isHardwareInput").invoke(input) as Boolean }.getOrDefault(false)

    /**
     * Inputs that ship with the TV. Streaming apps (Pluto, Tubi) register "tuner" inputs too, and
     * Amazon's News app registers one, so those are never treated as the antenna.
     */
    private fun builtIn(context: Context): List<TvInputInfo> =
        inputs(context).filter {
            val pkg = it.serviceInfo.packageName
            isSystem(context, it) && !pkg.startsWith("com.amazon.") && !pkg.contains("news", true)
        }.filter { rank(it) < 2 }.sortedBy { rank(it) }

    /** Digital (ATSC/DTV) tuners first; analog last, since US broadcasts are digital. */
    private fun rank(input: TvInputInfo): Int {
        val id = (input.serviceInfo.packageName + input.id).lowercase()
        return when {
            "atsc" in id || "dtv" in id || "dvb" in id -> 0
            "atv" in id || "analog" in id -> 2
            else -> 1
        }
    }

    /** The remembered tuner, else the TV's hardware tuner, else its only built-in tuner. */
    private fun tuner(context: Context): TvInputInfo? {
        val candidates = builtIn(context)
        val saved = prefs(context).getString(PREF, null)
        candidates.firstOrNull { it.id == saved }?.let { return it }
        if (saved != null) prefs(context).edit().remove(PREF).apply() // saved choice pointed at an app; forget it
        candidates.firstOrNull { rank(it) == 0 }?.let { return it }
        candidates.filter { isHardware(it) }.singleOrNull()?.let { return it }
        return candidates.filter { it.type == TvInputInfo.TYPE_TUNER }.singleOrNull()
    }

    /** Opens the tuner's own channel scan, asking once which input is the antenna if it isn't clear. */
    /** What the last scan attempt did, for Advanced → Testing. */
    @Volatile var lastScan: String = "Not tried since Shift TV started"

    /** Tuner inputs this TV offers, for Advanced → Testing. */
    fun describeInputs(context: Context): List<String> = inputs(context).map {
        "${label(context, it)} (${it.id})" + (if (isSystem(context, it)) "" else ", an app") + (if (it in builtIn(context)) ", tuner" else "")
    }

    fun scan(context: Context, chooseAgain: Boolean = false) {
        lastScan = "Scan pressed"
        if (chooseAgain) prefs(context).edit().remove(PREF).apply()
        if (!chooseAgain) tuner(context)?.let { if (setup(context, it)) return }
        // Not clear which input is the tuner: let the viewer pick from the TV's own inputs.
        val choices = builtIn(context).filter { runCatching { it.createSetupIntent() }.getOrNull() != null }
        if (choices.isNotEmpty()) {
            val tip = if (chooseAgain) "Pick the input you want to scan with. If none works, choose the last option." else null
            val labels = choices.map { "${label(context, it)}  (${it.serviceInfo.packageName})" } + "None of these: open Fire TV Live TV settings"
            AlertDialog.Builder(context)
                .setTitle(tip?.let { "Choose a different tuner" } ?: "Which one is your antenna tuner?")
                .setItems(labels.toTypedArray()) { _, i ->
                    runCatching {
                        val pick = choices.getOrNull(i)
                        if (pick == null) openSettings(context)
                        else {
                            prefs(context).edit().putString(PREF, pick.id).apply()
                            if (!setup(context, pick)) openSettings(context)
                        }
                    }.onFailure { toast(context, "That tuner didn't respond. Try another, or open Fire TV settings.") }
                }
                .show()
            return
        }
        openSettings(context)
    }

    /** Opens live antenna TV on the tuner's channels, or the Fire TV guide. */
    fun watch(context: Context) {
        HomeTakeover.visiting(context)
        val tuner = tuner(context)
        if (tuner != null && start(context, Intent(Intent.ACTION_VIEW, TvContract.buildChannelsUriForInput(tuner.id)))) return
        if (openPackage(context, "com.amazon.tv.livetv")) return
        toast(context, "No antenna channels yet. Choose Scan antenna channels first.")
    }

    private fun setup(context: Context, input: TvInputInfo): Boolean {
        val intent = runCatching { input.createSetupIntent() }.getOrNull()
        HomeTakeover.visiting(context)
        lastScan = "Tuner ${input.id}; setup screen ${intent?.component?.flattenToShortString() ?: "none"}"
        // Some TV tuners ignore setup requests from apps. With one-press setup done, open the
        // tuner's scan screen the way ADB does, which they accept.
        if (SelfSetup.isSetUp(context)) {
            Thread {
                val ok = runCatching {
                    intent?.component?.let { shellStart(context, it.flattenToString()) } == true || shellStartScan(context, input.serviceInfo.packageName)
                }.getOrDefault(false)
                lastScan += if (ok) "; opened through one-press setup" else "; one-press setup couldn't open it"
                if (!ok) android.os.Handler(android.os.Looper.getMainLooper()).post {
                    runCatching { if (intent == null || !start(context, intent)) openSettings(context) }
                }
            }.start()
            return true
        }
        val ok = intent != null && start(context, intent)
        lastScan += if (ok) "; opened directly (one-press setup not done)" else "; couldn't open it"
        return ok
    }

    private fun shellStart(context: Context, component: String): Boolean {
        val out = SelfSetup.shell(context, "am start -n $component")?.firstOrNull() ?: return false.also { lastScan += "; ADB didn't answer" }
        lastScan += "; am start $component: " + out.lines().lastOrNull { it.isNotBlank() }.orEmpty().take(120)
        return !out.contains("Error", true) && !out.contains("Exception", true)
    }

    /** Finds a scan or setup screen in the tuner's package and opens it. */
    private fun shellStartScan(context: Context, pkg: String): Boolean {
        val dump = SelfSetup.shell(context, "dumpsys package $pkg")?.firstOrNull() ?: return false
        val activities = Regex(Regex.escape(pkg) + "/([\\w.$]+)").findAll(dump).map { it.groupValues[1] }.distinct().toList()
        val keys = listOf("channelscan", "scan", "tuning", "setup", "wizard", "search")
        val best = activities.sortedBy { a -> keys.indexOfFirst { a.lowercase().contains(it) }.let { if (it < 0) 99 else it } }
            .filter { a -> keys.any { a.lowercase().contains(it) } }
        return best.any { shellStart(context, "$pkg/$it") }
    }

    private fun openSettings(context: Context) {
        HomeTakeover.visiting(context)
        lastScan += "; opened Fire TV Live TV settings"
        val opened = listOf(
            Intent().setClassName("com.amazon.tv.settings.v2", "com.amazon.tv.settings.v2.tv.livetv.LiveTvSettingsActivity"),
            Intent(Settings.ACTION_SETTINGS),
        ).any { start(context, it) }
        toast(context, if (opened) "Go to Live TV → Channel Scan." else "Open Fire TV Settings → Live TV → Channel Scan.")
    }

    private fun prefs(context: Context) = context.getSharedPreferences("shifttv", Context.MODE_PRIVATE)

    private fun start(context: Context, intent: Intent) =
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

    private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
}
