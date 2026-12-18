package com.irlovitt.shifttv

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Xml
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Free streaming channels straight from playlists (M3U) and guides (XMLTV), so Pluto TV, Samsung
 * TV Plus and any playlist the viewer adds play inside Shift with no app. Cached for a few hours.
 */
object FreeTv {
    data class Source(val id: String, val name: String, val playlists: List<String>, val guides: List<String>, val builtIn: Boolean = true)

    /** Built-in sources. Each lists backups, tried in order, because community lists move around. */
    val builtIn = listOf(
        Source(
            "pluto", "Pluto TV",
            listOf("https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plutotv_us.m3u", "https://raw.githubusercontent.com/BuddyChewChew/pluto/main/pluto_us.m3u"),
            listOf("https://i.mjh.nz/PlutoTV/us.xml.gz", "https://github.com/matthuisman/i.mjh.nz/raw/refs/heads/master/PlutoTV/us.xml.gz"),
        ),
        Source(
            "samsung", "Samsung TV Plus",
            listOf("https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/samsungtvplus_us.m3u"),
            listOf("https://i.mjh.nz/SamsungTVPlus/us.xml.gz", "https://i.mjh.nz/SamsungTVPlus/all.xml.gz"),
        ),
        Source(
            "plex", "Plex",
            listOf("https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plex_us.m3u"),
            listOf("https://i.mjh.nz/Plex/us.xml.gz", "https://i.mjh.nz/Plex/all.xml.gz"),
        ),
        Source(
            "roku", "The Roku Channel",
            listOf("https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/roku_all.m3u"),
            listOf("https://github.com/matthuisman/i.mjh.nz/raw/master/Roku/all.xml.gz"),
        ),
        Source("tubi", "Tubi (live channels)", listOf("https://www.apsattv.com/tubi.m3u"), emptyList()),
        Source("lg", "LG Channels", listOf("https://www.apsattv.com/lg.m3u"), emptyList()),
        Source(
            "freetv", "Free-TV (news and broadcasters' own free streams)",
            listOf("https://raw.githubusercontent.com/Free-TV/IPTV/master/playlists/playlist_usa.m3u8"), emptyList(),
        ),
    )

    private fun prefs(context: Context) = context.getSharedPreferences("shifttv", Context.MODE_PRIVATE)

    fun enabled(context: Context): Set<String> = prefs(context).getStringSet("free_tv_on", setOf("pluto", "samsung")) ?: emptySet()

    fun setEnabled(context: Context, id: String, on: Boolean) {
        val now = enabled(context).toMutableSet().apply { if (on) add(id) else remove(id) }
        prefs(context).edit().putStringSet("free_tv_on", now).apply()
    }

    fun custom(context: Context): List<Source> = runCatching {
        val arr = JSONArray(prefs(context).getString("free_tv_custom", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            Source(it.getString("id"), it.getString("name"), listOf(it.getString("m3u")), listOfNotNull(it.optString("epg").ifBlank { null }), builtIn = false)
        }
    }.getOrDefault(emptyList())

    fun addCustom(context: Context, name: String, m3u: String, epg: String?) {
        val arr = runCatching { JSONArray(prefs(context).getString("free_tv_custom", "[]")) }.getOrDefault(JSONArray())
        val id = "custom_" + System.currentTimeMillis()
        arr.put(JSONObject().put("id", id).put("name", name).put("m3u", m3u).put("epg", epg.orEmpty()))
        prefs(context).edit().putString("free_tv_custom", arr.toString()).apply()
        setEnabled(context, id, true)
    }

    fun removeCustom(context: Context, id: String) {
        val arr = runCatching { JSONArray(prefs(context).getString("free_tv_custom", "[]")) }.getOrDefault(JSONArray())
        val kept = JSONArray()
        for (i in 0 until arr.length()) if (arr.getJSONObject(i).getString("id") != id) kept.put(arr.getJSONObject(i))
        prefs(context).edit().putString("free_tv_custom", kept.toString()).apply()
    }

    fun allSources(context: Context) = builtIn + custom(context)

    /** A free channel: [TvChannel] for the guide plus where to play it from. */
    data class Channel(val tv: TvChannel, val stream: String, val logoUrl: String?, val epgId: String?)

    private fun cacheFile(context: Context, name: String) = File(File(context.cacheDir, "freetv").apply { mkdirs() }, name)

    private fun open(url: String): InputStream {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 60_000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) Shift-TV")
        }
        if (conn.responseCode != 200) { conn.disconnect(); error("HTTP ${conn.responseCode}") }
        val raw = conn.inputStream.buffered()
        // Gzipped guides: sniff the magic bytes rather than trusting the file name.
        raw.mark(2)
        val gz = raw.read() == 0x1f && raw.read() == 0x8b
        raw.reset()
        return if (gz) GZIPInputStream(raw) else raw
    }

    /** Downloads the first working URL to the cache unless a fresh copy exists. */
    private fun fetch(context: Context, key: String, urls: List<String>, maxAgeMs: Long): File? {
        val file = cacheFile(context, key)
        if (file.exists() && System.currentTimeMillis() - file.lastModified() < maxAgeMs && file.length() > 0) return file
        for (u in urls) {
            val ok = runCatching { open(u).use { i -> file.outputStream().use { i.copyTo(it) } }; file.length() > 0 }.getOrDefault(false)
            if (ok) return file
        }
        return file.takeIf { it.exists() && it.length() > 0 } // stale copy is better than nothing
    }

    /** Channels from every enabled source. Call off the main thread. */
    fun channels(context: Context): List<Channel> {
        val on = enabled(context)
        return allSources(context).filter { it.id in on }.flatMap { src ->
            val file = fetch(context, "${src.id}.v2.m3u", src.playlists, 6 * 3_600_000L) ?: return@flatMap emptyList<Channel>()
            val text = file.readText()
            // Many playlists name their own guide in the first line.
            text.lineSequence().firstOrNull { it.startsWith("#EXTM3U") }?.let { header ->
                attr.findAll(header).firstOrNull { it.groupValues[1].lowercase() in setOf("url-tvg", "x-tvg-url") }
                    ?.groupValues?.get(2)?.split(',')?.firstOrNull()?.trim()?.takeIf { it.startsWith("http") }
                    ?.let { cacheFile(context, "${src.id}.tvgurl").writeText(it) }
            }
            val dead = deadStreams(context)
            parseM3u(text, src).filter { !isDead(dead, it.stream) }
        }
    }

    private val attr = Regex("([a-zA-Z-]+)=\"([^\"]*)\"")

    private fun parseM3u(text: String, src: Source): List<Channel> {
        val out = mutableListOf<Channel>()
        var info: String? = null
        var n = 0
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXTINF") -> info = line
                line.isEmpty() || line.startsWith("#") -> {}
                info != null -> {
                    val attrs = attr.findAll(info!!).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    val name = info!!.substringAfterLast(',').trim().ifEmpty { attrs["tvg-name"] ?: "Channel" }
                    n++
                    val number = attrs["tvg-chno"] ?: attrs["channel-number"] ?: n.toString()
                    val id = -((src.id + "/" + (attrs["tvg-id"] ?: name) + "/" + line).hashCode().toLong() and 0x7fffffffL) - 1
                    val logo = attrs["tvg-logo"]?.ifBlank { null }
                    out += Channel(
                        TvChannel(id, "", number, name, null, null, src.name, group = attrs["group-title"]?.ifBlank { null }, stream = line, logoUrl = logo),
                        line, logo, attrs["tvg-id"]?.ifBlank { null },
                    )
                    info = null
                }
            }
        }
        return out
    }

    private val xmltvTime = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)

    private fun parseTime(s: String?): Long? = s?.let {
        runCatching { xmltvTime.parse(if (it.length > 15 && it[14] == ' ') it else it.take(14) + " +0000")?.time }.getOrNull()
    }

    /** Listings for the next [hours] hours for these channels, keyed by [TvChannel.id]. Call off the main thread. */
    fun programs(context: Context, channels: List<Channel>, hours: Int = 4): Map<Long, List<TvProgram>> {
        val now = System.currentTimeMillis()
        val until = now + hours * 3_600_000L
        val out = HashMap<Long, MutableList<TvProgram>>()
        channels.groupBy { it.tv.source }.forEach { (sourceName, list) ->
            val base = allSources(context).firstOrNull { it.name == sourceName } ?: return@forEach
            val fromPlaylist = cacheFile(context, "${base.id}.tvgurl").takeIf { it.exists() }?.readText()?.trim()
            val src = base.copy(guides = (base.guides + listOfNotNull(fromPlaylist)).distinct())
            if (src.guides.isEmpty()) return@forEach
            val byEpg = list.filter { it.epgId != null }.groupBy { it.epgId!! }
            val byName = list.groupBy { norm(it.tv.name) }
            val parsed = cacheFile(context, "${src.id}.guide2.json")
            val maxAge = DataStore.guideHours(context) * 3_600_000L
            val json = if (parsed.exists() && now - parsed.lastModified() < maxAge) runCatching { JSONObject(parsed.readText()) }.getOrNull() else null
            val data = json ?: run {
                val file = fetch(context, "${src.id}.xml", src.guides, maxAge) ?: return@forEach
                parseXmltv(file, byEpg.keys, byName.keys, now - 3_600_000L, now + 8 * 3_600_000L).also { parsed.writeText(it.toString()) }
            }
            val names = data.optJSONObject("_names")
            // Match by ID first; channels whose ID isn't in the guide are matched by name.
            val matched = HashMap<String, MutableList<Channel>>()
            list.forEach { ch ->
                val id = ch.epgId?.takeIf { data.has(it) } ?: names?.optString(norm(ch.tv.name))?.ifBlank { null } ?: return@forEach
                matched.getOrPut(id) { mutableListOf() } += ch
            }
            matched.forEach { (epgId, chans) ->
                val arr = data.optJSONArray(epgId) ?: return@forEach
                val progs = (0 until arr.length()).map { arr.getJSONObject(it) }
                    .map { TvProgram(0, it.getString("t"), it.getLong("s"), it.getLong("e"), it.optString("d").ifBlank { null }) }
                    .filter { it.end > now - 30 * 60_000L && it.start < until }
                chans.forEach { ch -> out.getOrPut(ch.tv.id) { mutableListOf() } += progs.map { it.copy(channelId = ch.tv.id) } }
            }
        }
        return out
    }

    /** Streams through an XMLTV file keeping only wanted channels and a time window. */
    private fun norm(s: String) = s.lowercase().replace(Regex("\\b(hd|tv|channel)\\b"), "").replace(Regex("[^a-z0-9]"), "")

    private fun parseXmltv(file: File, wantedIds: Set<String>, wantedNames: Set<String>, from: Long, to: Long): JSONObject {
        val result = JSONObject()
        val names = JSONObject()
        val wanted = wantedIds.toMutableSet()
        var channelId: String? = null
        file.inputStream().buffered().use { input ->
            val p = Xml.newPullParser()
            p.setInput(input, null)
            var channel: String? = null
            var start = 0L
            var stop = 0L
            var title: String? = null
            var desc: String? = null
            var keep = false
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                when (p.eventType) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "channel" -> channelId = p.getAttributeValue(null, "id")
                        "display-name" -> channelId?.let { id ->
                            val n = norm(p.nextText())
                            if (n in wantedNames && !names.has(n)) { names.put(n, id); wanted += id }
                        }
                        "programme" -> {
                            channel = p.getAttributeValue(null, "channel")
                            start = parseTime(p.getAttributeValue(null, "start")) ?: 0
                            stop = parseTime(p.getAttributeValue(null, "stop")) ?: 0
                            keep = channel in wanted && stop > from && start < to
                            title = null; desc = null
                        }
                        "title" -> if (keep && title == null) title = p.nextText()
                        "desc" -> if (keep && desc == null) desc = p.nextText()
                    }
                    XmlPullParser.END_TAG -> if (p.name == "channel") channelId = null else if (p.name == "programme" && keep && channel != null) {
                        val arr = result.optJSONArray(channel) ?: JSONArray().also { result.put(channel, it) }
                        arr.put(JSONObject().put("t", title.orEmpty()).put("s", start).put("e", stop).put("d", desc.orEmpty()))
                    }
                }
            }
        }
        result.put("_names", names)
        return result
    }

    // Channels that failed to play recently are hidden for a day.
    private fun deadKey(stream: String) = stream.hashCode().toString()

    fun markDead(context: Context, stream: String) {
        val p = prefs(context)
        val set = (p.getStringSet("free_tv_dead", emptySet()) ?: emptySet()).toMutableSet()
        set.removeAll { it.startsWith(deadKey(stream) + "@") }
        set += deadKey(stream) + "@" + System.currentTimeMillis()
        p.edit().putStringSet("free_tv_dead", set).apply()
    }

    fun deadStreams(context: Context): Set<String> {
        val cutoff = System.currentTimeMillis() - 86_400_000L
        return (prefs(context).getStringSet("free_tv_dead", emptySet()) ?: emptySet())
            .filter { (it.substringAfter('@').toLongOrNull() ?: 0) > cutoff }.map { it.substringBefore('@') }.toSet()
    }

    fun clearDead(context: Context) = prefs(context).edit().remove("free_tv_dead").apply()

    fun isDead(dead: Set<String>, stream: String) = deadKey(stream) in dead

    // Pictures already decoded, kept to about 24 MB so scrolling back doesn't redo the work.
    private val memory = object : android.util.LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    // At most four pictures download or decode at once, however fast the list scrolls.
    private val gate = java.util.concurrent.Semaphore(4)

    fun logo(context: Context, url: String, max: Int = 400): ImageBitmap? {
        val mk = if (max == 400) url else "$max|$url"
        memory.get(mk)?.let { return it }
        gate.acquire()
        try {
            memory.get(mk)?.let { return it }
            val file = cacheFile(context, "logo_" + url.hashCode() + ".img")
            if (!file.exists()) runCatching {
                val tmp = java.io.File(file.path + ".part")
                open(url).use { i -> tmp.outputStream().use { i.copyTo(it) } }
                tmp.renameTo(file)
            }
            if (!file.exists() || file.length() == 0L) return null
            return decodeSmall(file.path, max)?.also { if (max <= 400) memory.put(mk, it) }
        } finally {
            gate.release()
        }
    }

    /** Decodes a picture no bigger than needed on screen; huge logos would otherwise eat the TV's memory. */
    fun decodeSmall(path: String, max: Int = 400): ImageBitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= max) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    }.getOrNull()
}

/**
 * Video player for free channels. Many services hand out addresses that redirect between http and
 * https and turn away players that don't look like a browser, so allow both.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun freeTvItem(url: String): androidx.media3.common.MediaItem {
    // Free channels are live HLS streams, but many links (jmp2.uk/...) have no .m3u8 to say so.
    val path = url.substringBefore('?').lowercase()
    val b = androidx.media3.common.MediaItem.Builder().setUri(url)
    when {
        HdHomeRun.isStream(url) -> b.setMimeType(androidx.media3.common.MimeTypes.VIDEO_MP2T)
        path.endsWith(".mpd") -> b.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_MPD)
        path.endsWith(".mp4") || path.endsWith(".ts") || path.endsWith(".mp3") || path.endsWith(".aac") -> {}
        else -> b.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
    }
    return b.build()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun freeTvPlayer(context: Context): androidx.media3.exoplayer.ExoPlayer {
    val http = androidx.media3.datasource.DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36")
        .setConnectTimeoutMs(10_000)
        .setReadTimeoutMs(15_000)
    val data = androidx.media3.datasource.DefaultDataSource.Factory(context, http)
    return androidx.media3.exoplayer.ExoPlayer.Builder(context)
        .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(data))
        .build()
}
