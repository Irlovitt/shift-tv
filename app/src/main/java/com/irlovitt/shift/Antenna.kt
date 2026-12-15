package com.irlovitt.shift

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
    /**
     * Only the TV's own tuner: a tuner-type input, or a non-HDMI input that ships with the TV.
     * Streaming apps (Tubi, Pluto) also register inputs; those are skipped.
     */
    private fun tuners(context: Context): List<TvInputInfo> {
        val tim = context.getSystemService(TvInputManager::class.java) ?: return emptyList()
        val inputs = runCatching { tim.tvInputList }.getOrDefault(emptyList())
        fun isSystem(input: TvInputInfo) = runCatching {
            val flags = context.packageManager.getApplicationInfo(input.serviceInfo.packageName, 0).flags
            flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        }.getOrDefault(false)
        val system = inputs.filter { !it.isPassthroughInput && isSystem(it) }
        return system.filter { it.type == TvInputInfo.TYPE_TUNER } + system.filter { it.type != TvInputInfo.TYPE_TUNER }
    }

    /** Opens the tuner's own channel scan. Says what to do if Fire OS doesn't expose it. */
    fun scan(context: Context) {
        for (input in tuners(context)) {
            val setup = runCatching { input.createSetupIntent() }.getOrNull() ?: continue
            if (start(context, setup)) return
        }
        val fallbacks = listOf(
            Intent().setClassName("com.amazon.tv.settings.v2", "com.amazon.tv.settings.v2.tv.livetv.LiveTvSettingsActivity"),
            Intent(Settings.ACTION_SETTINGS),
        )
        if (fallbacks.any { start(context, it) }) {
            toast(context, "Shift couldn't open the scan directly. In Settings, go to Live TV → Channel Scan.")
        } else {
            toast(context, "Couldn't open the channel scan. Open Fire TV Settings → Live TV → Channel Scan.")
        }
    }

    /** Opens live antenna TV on the tuner's channels, or the Fire TV guide. */
    fun watch(context: Context) {
        val tuner = tuners(context).firstOrNull()
        if (tuner != null && start(context, Intent(Intent.ACTION_VIEW, TvContract.buildChannelsUriForInput(tuner.id)))) return
        if (openPackage(context, "com.amazon.tv.livetv")) return
        if (start(context, Intent(Intent.ACTION_VIEW, TvContract.Channels.CONTENT_URI))) return
        toast(context, "No antenna channels yet. Choose Scan antenna channels first.")
    }

    private fun start(context: Context, intent: Intent) =
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

    private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
}
