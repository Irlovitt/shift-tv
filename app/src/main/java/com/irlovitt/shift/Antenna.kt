package com.irlovitt.shift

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
        inputs(context).filter { isSystem(context, it) && !it.serviceInfo.packageName.contains("news", true) }

    /** The remembered tuner, else the TV's hardware tuner, else its only built-in tuner. */
    private fun tuner(context: Context): TvInputInfo? {
        val candidates = builtIn(context)
        val saved = prefs(context).getString(PREF, null)
        candidates.firstOrNull { it.id == saved }?.let { return it }
        if (saved != null) prefs(context).edit().remove(PREF).apply() // saved choice pointed at an app; forget it
        candidates.filter { isHardware(it) }.singleOrNull()?.let { return it }
        return candidates.filter { it.type == TvInputInfo.TYPE_TUNER }.singleOrNull()
    }

    /** Opens the tuner's own channel scan, asking once which input is the antenna if it isn't clear. */
    fun scan(context: Context, chooseAgain: Boolean = false) {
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
                    val pick = choices.getOrNull(i)
                    if (pick == null) openSettings(context)
                    else {
                        prefs(context).edit().putString(PREF, pick.id).apply()
                        if (!setup(context, pick)) openSettings(context)
                    }
                }
                .show()
            return
        }
        openSettings(context)
    }

    /** Opens live antenna TV on the tuner's channels, or the Fire TV guide. */
    fun watch(context: Context) {
        val tuner = tuner(context)
        if (tuner != null && start(context, Intent(Intent.ACTION_VIEW, TvContract.buildChannelsUriForInput(tuner.id)))) return
        if (openPackage(context, "com.amazon.tv.livetv")) return
        toast(context, "No antenna channels yet. Choose Scan antenna channels first.")
    }

    private fun setup(context: Context, input: TvInputInfo): Boolean {
        val intent = runCatching { input.createSetupIntent() }.getOrNull() ?: return false
        return start(context, intent)
    }

    private fun openSettings(context: Context) {
        val opened = listOf(
            Intent().setClassName("com.amazon.tv.settings.v2", "com.amazon.tv.settings.v2.tv.livetv.LiveTvSettingsActivity"),
            Intent(Settings.ACTION_SETTINGS),
        ).any { start(context, it) }
        toast(context, if (opened) "Go to Live TV → Channel Scan." else "Open Fire TV Settings → Live TV → Channel Scan.")
    }

    private fun prefs(context: Context) = context.getSharedPreferences("shift", Context.MODE_PRIVATE)

    private fun start(context: Context, intent: Intent) =
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

    private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
}
