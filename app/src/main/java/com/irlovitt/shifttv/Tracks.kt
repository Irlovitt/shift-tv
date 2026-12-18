package com.irlovitt.shifttv

import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import java.util.Locale

/**
 * Subtitles and audio tracks for Shift's video player: finds subtitle files next to a video,
 * offers a picker on the remote's Menu button, and remembers the languages you choose.
 */
object Tracks {
    val subtitleExtensions = setOf("srt", "vtt", "ass", "ssa")
    private fun prefs(c: Context) = c.getSharedPreferences("shifttv_tracks", Context.MODE_PRIVATE)

    fun mime(nameOrCodec: String): String = when (nameOrCodec.substringAfterLast('.').lowercase()) {
        "vtt", "webvtt" -> MimeTypes.TEXT_VTT
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        else -> MimeTypes.APPLICATION_SUBRIP
    }

    /** Guesses a subtitle file's language from names like "Movie.en.srt" or "Movie.English.srt". */
    fun languageFromName(name: String): String? {
        val parts = name.substringBeforeLast('.').split('.', '_', ' ', '-')
        val tag = parts.drop(1).lastOrNull { it.isNotBlank() && !it.equals("forced", true) && !it.equals("sdh", true) } ?: return null
        if (tag.length in 2..3) return tag.lowercase()
        return Locale.getAvailableLocales().firstOrNull { it.getDisplayLanguage(Locale.ENGLISH).equals(tag, true) }?.language
    }

    fun label(lang: String?): String = lang?.takeIf { it.isNotBlank() && it != "und" }?.let {
        Locale.forLanguageTag(it).getDisplayLanguage(Locale.getDefault()).replaceFirstChar { c -> c.uppercase() }.ifBlank { it }
    } ?: "Unknown language"

    /** Subtitle files beside a video on USB, the TV or a share. Call off the main thread. */
    fun sideFiles(context: Context, uri: String): List<MediaItem.SubtitleConfiguration> {
        val u = Uri.parse(uri)
        val found: List<String> = when (u.scheme) {
            "smb" -> MusicFiles.shareSiblings(context, u, subtitleExtensions)
            null, "file" -> {
                val f = File(u.path ?: uri)
                val base = f.nameWithoutExtension.lowercase()
                f.parentFile?.listFiles()?.filter { it.name.lowercase().startsWith(base) && it.extension.lowercase() in subtitleExtensions }
                    ?.map { Uri.fromFile(it).toString() }.orEmpty()
            }
            else -> emptyList()
        }
        return found.map { s ->
            val name = Uri.decode(s.substringAfterLast('/'))
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(s))
                .setMimeType(mime(name))
                .setLanguage(languageFromName(name))
                .setLabel(name.substringBeforeLast('.'))
                .build()
        }
    }

    /** Applies the remembered choices: subtitle language (or off) and audio language. */
    fun applyPreferences(context: Context, player: ExoPlayer) {
        val p = prefs(context)
        val b = player.trackSelectionParameters.buildUpon()
        p.getString("audio", null)?.let { b.setPreferredAudioLanguage(it) }
        val text = p.getString("text", null)
        if (text == null) b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        else b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setPreferredTextLanguage(text).setSelectUndeterminedTextLanguage(true)
        player.trackSelectionParameters = b.build()
    }

    private data class Option(val label: String, val group: Tracks.Group?, val index: Int, val language: String?)

    private fun options(player: ExoPlayer, type: Int): List<Option> = player.currentTracks.groups.filter { it.type == type }.flatMap { g ->
        (0 until g.length).filter { g.isTrackSupported(it) }.map { i ->
            val f = g.getTrackFormat(i)
            val extra = buildList {
                f.label?.takeIf { it.isNotBlank() }?.let { add(it) }
                if (type == C.TRACK_TYPE_AUDIO) when {
                    f.channelCount >= 8 -> add("7.1")
                    f.channelCount >= 6 -> add("5.1 surround")
                    f.channelCount == 2 -> add("Stereo")
                }
                if (f.selectionFlags and C.SELECTION_FLAG_FORCED != 0) add("Forced")
            }
            Option(label(f.language) + if (extra.isEmpty()) "" else " · " + extra.joinToString(" · "), g, i, f.language)
        }
    }

    /** The Menu-button picker: Subtitles, then Audio. */
    fun showPicker(context: Context, player: ExoPlayer) {
        val subs = options(player, C.TRACK_TYPE_TEXT)
        val audio = options(player, C.TRACK_TYPE_AUDIO)
        val textOff = C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes
        val currentSub = subs.firstOrNull { !textOff && it.group!!.isTrackSelected(it.index) }?.label ?: "Off"
        val currentAudio = audio.firstOrNull { it.group!!.isTrackSelected(it.index) }?.label ?: "Default"
        val top = arrayOf("Subtitles: $currentSub", "Audio: $currentAudio")
        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Subtitles and audio")
            .setItems(top) { _, which ->
                if (which == 0) pick(context, player, C.TRACK_TYPE_TEXT, listOf(Option("Off", null, -1, null)) + subs)
                else pick(context, player, C.TRACK_TYPE_AUDIO, audio)
            }
            .show()
    }

    private fun pick(context: Context, player: ExoPlayer, type: Int, list: List<Option>) {
        if (list.isEmpty()) {
            android.widget.Toast.makeText(context, "This video has only one audio track.", android.widget.Toast.LENGTH_SHORT).show(); return
        }
        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(if (type == C.TRACK_TYPE_TEXT) "Subtitles" else "Audio")
            .setItems(list.map { it.label }.toTypedArray()) { _, which ->
                val o = list[which]
                val b = player.trackSelectionParameters.buildUpon()
                val p = prefs(context).edit()
                if (o.group == null) {
                    b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true); p.remove("text")
                } else {
                    b.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, o.index))
                    if (type == C.TRACK_TYPE_TEXT) p.putString("text", o.language ?: "und") else o.language?.let { p.putString("audio", it) }
                }
                p.apply()
                player.trackSelectionParameters = b.build()
            }
            .show()
    }
}
