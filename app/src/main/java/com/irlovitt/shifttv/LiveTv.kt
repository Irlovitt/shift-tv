package com.irlovitt.shifttv

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.BitmapFactory
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/** A channel from Fire TV's channel list: an antenna station or a streaming app's channel. */
data class TvChannel(
    val id: Long,
    val inputId: String,
    val number: String,
    val name: String,
    val packageName: String?,
    val appLink: String?,
    val source: String,
    /** Category within a free source (News, Movies...). */
    val group: String? = null,
    /** For free streaming channels: the stream address Shift plays itself. */
    val stream: String? = null,
    val logoUrl: String? = null,
)

/** One listing in the guide. */
data class TvProgram(val channelId: Long, val title: String, val start: Long, val end: Long, val description: String?)

/**
 * Reads Fire TV's shared TV database (channels and listings), the same one its tuner and Live TV
 * use. Reads directly when Android allows it, otherwise through the one-press ADB link.
 */
object LiveTv {
    var lastSource: String = ""
        private set

    /** The TV's own channels (its antenna tuner), as Fire TV scanned them. */
    const val FIRE_TV = "Fire TV channels"

    /** Whether Fire TV has actually let Shift TV read its channel list (granted by one-press setup). */
    fun canRead(context: Context) =
        context.checkSelfPermission("com.android.providers.tv.permission.READ_EPG_DATA") == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** What Shift TV can see of Fire TV's channel list, for Advanced → Testing. Call off the main thread. */
    fun diagnose(context: Context): List<String> {
        val lines = mutableListOf("Permission to read Fire TV's channels: " + if (canRead(context)) "granted" else "not granted")
        runCatching {
            val perInput = linkedMapOf<String, IntArray>()
            context.contentResolver.query(TvContract.Channels.CONTENT_URI, arrayOf(TvContract.Channels.COLUMN_INPUT_ID, TvContract.Channels.COLUMN_PACKAGE_NAME, TvContract.Channels.COLUMN_BROWSABLE), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val key = "${c.getString(0)} (${c.getString(1)})"
                    val n = perInput.getOrPut(key) { IntArray(2) }
                    if (!c.isNull(2) && c.getInt(2) == 0) n[1]++ else n[0]++
                }
            }
            lines += "Channels Fire TV shares: " + perInput.values.sumOf { it[0] + it[1] }
            perInput.forEach { (k, n) -> lines += "  $k: ${n[0]} shown, ${n[1]} hidden in Fire TV" }
        }.onFailure { lines += "Reading the list failed: ${it.javaClass.simpleName}" }
        // Fire OS may share nothing directly even with permission; ADB sees the whole list.
        runCatching {
            val out = SelfSetup.shell(context, "content query --uri content://android.media.tv/channel --projection input_id:package_name:browsable")?.firstOrNull()
            if (out == null) lines += "Through ADB: no answer (is ADB debugging on?)"
            else {
                val rows = parseRows(out, listOf("input_id", "package_name", "browsable"))
                lines += "Through ADB: ${rows.size} channels" + if (rows.isEmpty()) " (${out.lineSequence().firstOrNull { it.isNotBlank() }?.take(120) ?: "empty answer"})" else ""
                rows.groupBy { "${it["input_id"]} (${it["package_name"]})" }.forEach { (k, list) ->
                    lines += "  $k: ${list.count { it["browsable"] != "0" }} shown, ${list.count { it["browsable"] == "0" }} hidden"
                }
            }
        }.onFailure { lines += "Through ADB failed: ${it.javaClass.simpleName}" }
        // Some tuners (MediaTek's) keep channels in their own database, not Android's. Look for it.
        runCatching {
            val dump = SelfSetup.shell(context, "dumpsys package providers")?.firstOrNull().orEmpty()
            val auths = Regex("\\[([\\w.;-]+)]:").findAll(dump).flatMap { it.groupValues[1].split(';') }
                .filter { Regex("tv|channel|epg|guide|dtv|mediatek|mtk|tuner", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                .distinct().toList()
            // Only the likely ones (Amazon Live TV, the tuner, anything named channel/EPG), skipping
            // startup and lifecycle helpers. Each is asked a few likely addresses; a refusal names the
            // permission it wants, which is useful too.
            val likely = auths.filter { Regex("livetv|tunerdetail|channel|epg|lineup|guide|atsctuner|tvprovider", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                .filterNot { Regex("startup|lifecycle|workmanager|picasso|datadog", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            lines += "Channel databases on this TV: ${auths.size}, likely: ${likely.size}"
            val paths = listOf("", "/channel", "/channels", "/tuner", "/tunerdetails", "/programs")
            val outs = SelfSetup.shell(context, *likely.flatMap { a -> paths.map { "content query --uri content://$a$it" } }.toTypedArray()).orEmpty()
            likely.forEachIndexed { i, a ->
                lines += "  $a"
                paths.forEachIndexed { j, path ->
                    val out = outs.getOrNull(i * paths.size + j).orEmpty()
                    val rows = out.lineSequence().count { it.startsWith("Row:") }
                    val note = when {
                        rows > 0 -> "$rows rows: " + out.lineSequence().first { it.startsWith("Row:") }.take(160)
                        else -> out.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("at ") }?.take(110) ?: "nothing"
                    }
                    lines += "     ${path.ifEmpty { "/" }}  $note"
                }
            }
        }.onFailure { lines += "Looking for channel databases failed: ${it.javaClass.simpleName}" }
        lines += "Last read: " + lastSource.ifEmpty { "not yet" }
        return lines
    }

    /** All channels, antenna first, then by source and number. Call off the main thread. */
    fun channels(context: Context): List<TvChannel> {
        val direct = runCatching { queryChannels(context) }.getOrNull()
        val list = if (!direct.isNullOrEmpty()) { lastSource = "direct"; direct }
        else { lastSource = "adb"; adbChannels(context) }
        return list.sortedWith(compareBy<TvChannel>({ if (it.source == FIRE_TV) 0 else 2 }, { it.source }, { numberKey(it.number) }, { it.name }))
    }

    private fun numberKey(n: String): Double = n.replace('-', '.').toDoubleOrNull() ?: Double.MAX_VALUE

    private fun sourceName(context: Context, inputId: String, pkg: String?): String {
        val tim = context.getSystemService(TvInputManager::class.java)
        val input = runCatching { tim?.getTvInputInfo(inputId) }.getOrNull()
        val system = pkg?.let { p ->
            runCatching { context.packageManager.getApplicationInfo(p, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0 }.getOrDefault(false)
        } ?: true
        if (system && pkg?.contains("news", true) != true && input != null && !input.isPassthroughInput) return FIRE_TV
        val label = pkg?.let { runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(it, 0)).toString() }.getOrNull() }
        return label ?: input?.loadLabel(context)?.toString() ?: "Other"
    }

    private fun queryChannels(context: Context): List<TvChannel> {
        val cols = arrayOf(
            TvContract.Channels._ID, TvContract.Channels.COLUMN_INPUT_ID, TvContract.Channels.COLUMN_DISPLAY_NUMBER,
            TvContract.Channels.COLUMN_DISPLAY_NAME, TvContract.Channels.COLUMN_PACKAGE_NAME,
            TvContract.Channels.COLUMN_APP_LINK_INTENT_URI, TvContract.Channels.COLUMN_BROWSABLE,
        )
        val out = mutableListOf<TvChannel>()
        context.contentResolver.query(TvContract.Channels.CONTENT_URI, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (!c.isNull(6) && c.getInt(6) == 0) continue
                val input = c.getString(1) ?: continue
                val pkg = c.getString(4)
                out += TvChannel(c.getLong(0), input, c.getString(2).orEmpty(), c.getString(3).orEmpty(), pkg, c.getString(5), sourceName(context, input, pkg))
            }
        }
        return out
    }

    /** `content query` output: "Row: 0 _id=12, input_id=..., display_number=7.1, ..." */
    private fun parseRows(text: String, keys: List<String>): List<Map<String, String>> =
        text.lineSequence().filter { it.startsWith("Row:") }.map { line ->
            val body = line.substringAfter(' ').substringAfter(' ')
            val map = mutableMapOf<String, String>()
            // Split at ", key=" boundaries for the known keys so values with commas survive.
            var rest = body
            val order = keys.mapNotNull { k -> rest.indexOf("$k=").takeIf { it >= 0 }?.let { k to it } }.sortedBy { it.second }
            order.forEachIndexed { i, (k, pos) ->
                val start = pos + k.length + 1
                val end = order.getOrNull(i + 1)?.second?.let { it - 2 } ?: rest.length
                map[k] = rest.substring(start, end.coerceAtLeast(start)).let { if (it == "NULL") "" else it }
            }
            map
        }.toList()

    private fun adbChannels(context: Context): List<TvChannel> {
        val keys = listOf("_id", "input_id", "display_number", "display_name", "package_name", "app_link_intent_uri", "browsable")
        val out = SelfSetup.shell(context, "content query --uri content://android.media.tv/channel --projection ${keys.joinToString(":")}")?.firstOrNull()
            ?: return emptyList()
        return parseRows(out, keys).mapNotNull { r ->
            if (r["browsable"] == "0") return@mapNotNull null
            val id = r["_id"]?.toLongOrNull() ?: return@mapNotNull null
            val input = r["input_id"].orEmpty()
            val pkg = r["package_name"]?.ifBlank { null }
            TvChannel(id, input, r["display_number"].orEmpty(), r["display_name"].orEmpty(), pkg, r["app_link_intent_uri"]?.ifBlank { null }, sourceName(context, input, pkg))
        }
    }

    /** Listings from now to [hours] ahead, by channel. Call off the main thread. */
    fun programs(context: Context, hours: Int = 4): Map<Long, List<TvProgram>> {
        // From half an hour back, so the guide's first time slot is filled in.
        val now = System.currentTimeMillis() - 30 * 60_000L
        val end = now + hours * 3_600_000L
        val direct = runCatching {
            val out = mutableListOf<TvProgram>()
            val cols = arrayOf(
                TvContract.Programs.COLUMN_CHANNEL_ID, TvContract.Programs.COLUMN_TITLE,
                TvContract.Programs.COLUMN_START_TIME_UTC_MILLIS, TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS,
                TvContract.Programs.COLUMN_SHORT_DESCRIPTION,
            )
            context.contentResolver.query(
                TvContract.Programs.CONTENT_URI, cols,
                "${TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS} > ? AND ${TvContract.Programs.COLUMN_START_TIME_UTC_MILLIS} < ?",
                arrayOf(now.toString(), end.toString()), null,
            )?.use { c ->
                while (c.moveToNext()) out += TvProgram(c.getLong(0), c.getString(1).orEmpty(), c.getLong(2), c.getLong(3), c.getString(4))
            }
            out
        }.getOrNull()
        val list = if (!direct.isNullOrEmpty()) direct else adbPrograms(context, now, end)
        return list.sortedBy { it.start }.groupBy { it.channelId }
    }

    private fun adbPrograms(context: Context, now: Long, end: Long): List<TvProgram> {
        val keys = listOf("channel_id", "title", "start_time_utc_millis", "end_time_utc_millis", "short_description")
        val out = SelfSetup.shell(
            context,
            "content query --uri content://android.media.tv/program --projection ${keys.joinToString(":")} " +
                "--where \"end_time_utc_millis>$now AND start_time_utc_millis<$end\"",
        )?.firstOrNull() ?: return emptyList()
        return parseRows(out, keys).mapNotNull { r ->
            TvProgram(
                r["channel_id"]?.toLongOrNull() ?: return@mapNotNull null,
                r["title"].orEmpty(),
                r["start_time_utc_millis"]?.toLongOrNull() ?: 0,
                r["end_time_utc_millis"]?.toLongOrNull() ?: 0,
                r["short_description"]?.ifBlank { null },
            )
        }
    }

    fun logo(context: Context, channel: TvChannel): ImageBitmap? = runCatching {
        val uri = TvContract.buildChannelLogoUri(channel.id)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 200) sample *= 2
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap() }
    }.getOrNull()

    /** Watches a channel: antenna channels play inside Shift; app channels open their app on that channel. */
    fun watch(context: Context, channel: TvChannel) {
        // Antenna channels read from Fire TV's guide: Fire TV's guide changes to them.
        if (FireGuide.isImported(channel)) {
            FireGuide.play(context, channel.number)
            return
        }
        if (channel.stream != null) {
            StreamPlayerActivity.start(context, channel)
            return
        }
        if (channel.source == FIRE_TV || channel.appLink == null) {
            LiveTvActivity.start(context, channel)
            return
        }
        val opened = runCatching {
            context.startActivity(Intent.parseUri(channel.appLink, Intent.URI_INTENT_SCHEME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!opened) LiveTvActivity.start(context, channel)
    }

    fun channelUri(channel: TvChannel) = ContentUris.withAppendedId(TvContract.Channels.CONTENT_URI, channel.id)
}
