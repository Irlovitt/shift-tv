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

    /** The remembered tuner, else the one input Android marks as a tuner. */
    private fun tuner(context: Context): TvInputInfo? {
        val all = inputs(context)
        val saved = prefs(context).getString(PREF, null)
        all.firstOrNull { it.id == saved }?.let { return it }
        return all.filter { it.type == TvInputInfo.TYPE_TUNER }.singleOrNull()
    }

    /** Opens the tuner's own channel scan, asking once which input is the antenna if it isn't clear. */
    fun scan(context: Context) {
        tuner(context)?.let { if (setup(context, it)) return }
        // Not clear which input is the tuner: let the viewer pick from the TV's own inputs.
        val choices = inputs(context).filter { isSystem(context, it) || it.type == TvInputInfo.TYPE_TUNER }
            .filter { runCatching { it.createSetupIntent() }.getOrNull() != null }
        if (choices.isNotEmpty()) {
            val labels = choices.map { label(context, it) } + "None of these: open Fire TV Live TV settings"
            AlertDialog.Builder(context)
                .setTitle("Which one is your antenna tuner?")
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
