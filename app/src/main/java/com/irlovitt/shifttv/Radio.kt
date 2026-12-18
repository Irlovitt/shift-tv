package com.irlovitt.shifttv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A live music station. */
data class Station(
    val id: String,
    val name: String,
    val stream: String,
    val logo: String?,
    val detail: String,
    val source: String,
    /** A second address for the same station, tried if the first won't play. */
    val fallback: String? = null,
)

/**
 * Live music for the Music tab: SomaFM's curated channels and the Radio Browser directory of
 * real radio stations. Free, no account. Lists are cached for a few hours.
 */
object Radio {
    private val mirrors = listOf("https://de1.api.radio-browser.info", "https://nl1.api.radio-browser.info", "https://at1.api.radio-browser.info")

    /** Genre rows, in order, with the Radio Browser tag each uses. */
    val genres = listOf(
        "Pop" to "pop", "Rock" to "rock", "Hip hop" to "hip hop", "Country" to "country", "Jazz" to "jazz",
        "Classical" to "classical", "Electronic" to "electronic", "Chill and lo-fi" to "chillout",
        "Oldies" to "oldies", "R&B and soul" to "soul", "Latin" to "latin", "News and talk" to "news",
    )

    private fun get(url: String): String? = runCatching {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000; readTimeout = 15_000; setRequestProperty("User-Agent", "Shift-TV/1.0")
        }
        if (c.responseCode != 200) null else c.inputStream.use { it.readBytes().decodeToString() }
    }.getOrNull()

    private fun cached(context: Context, key: String, maxAgeMs: Long, load: () -> String?): String? {
        val f = File(File(context.cacheDir, "radio").apply { mkdirs() }, key)
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < maxAgeMs) return f.readText()
        val fresh = load()
        if (fresh != null) { f.writeText(fresh); return fresh }
        return f.takeIf { it.exists() }?.readText()
    }

    /** SomaFM's channels. Call off the main thread. */
    fun soma(context: Context): List<Station> {
        val text = cached(context, "soma.json", 12 * 3_600_000L) { get("https://api.somafm.com/channels.json") } ?: return emptyList()
        return runCatching {
            val arr = JSONObject(text).getJSONArray("channels")
            (0 until arr.length()).map { arr.getJSONObject(it) }.map { c ->
                val id = c.getString("id")
                Station(
                    "soma:$id", c.getString("title"),
                    // SomaFM's direct 128k MP3 stream for each channel.
                    "https://ice1.somafm.com/$id-128-mp3",
                    c.optString("xlimage").ifBlank { c.optString("largeimage").ifBlank { null } },
                    c.optString("description"), "SomaFM",
                    fallback = "https://ice2.somafm.com/$id-128-mp3",
                )
            }
        }.getOrDefault(emptyList())
    }

    /** Popular stations for a tag (or overall when null), working streams only. Call off the main thread. */
    fun stations(context: Context, tag: String?, limit: Int = 30): List<Station> {
        val key = "rb_${tag ?: "top"}.json"
        val path = if (tag == null) "/json/stations/topclick/$limit?hidebroken=true"
        else "/json/stations/search?tag=${URLEncoder.encode(tag, "UTF-8")}&order=clickcount&reverse=true&limit=$limit&hidebroken=true"
        val text = cached(context, key, 6 * 3_600_000L) { mirrors.firstNotNullOfOrNull { get(it + path) } } ?: return emptyList()
        return runCatching {
            val arr = JSONArray(text)
            (0 until arr.length()).map { arr.getJSONObject(it) }.mapNotNull { s ->
                val url = s.optString("url_resolved").ifBlank { s.optString("url") }.ifBlank { return@mapNotNull null }
                val alt = s.optString("url").takeIf { it.isNotBlank() && it != url }
                val detail = listOf(s.optString("country"), s.optString("tags").split(',').take(3).joinToString(", "))
                    .filter { it.isNotBlank() }.joinToString(" · ")
                Station("rb:" + s.optString("stationuuid"), s.optString("name").trim(), url, s.optString("favicon").ifBlank { null }, detail, "Radio", alt)
            }.distinctBy { it.name.lowercase() }
        }.getOrDefault(emptyList())
    }

    /**
     * Some stations give a playlist file (.pls, .m3u, .asx) that names the real stream. The player
     * can't open those, so read the first stream address out of it. Call off the main thread.
     */
    fun resolve(url: String): String {
        val path = url.substringBefore('?').lowercase()
        if (!(path.endsWith(".pls") || (path.endsWith(".m3u") && !path.endsWith(".m3u8")) || path.endsWith(".asx") || path.endsWith(".xspf"))) return url
        val text = get(url) ?: return url
        return Regex("(https?://[^\\s\"'<>]+)").findAll(text).map { it.value.trim() }
            .firstOrNull { it != url } ?: url
    }

    // Favorites, saved on the TV.
    private fun prefs(context: Context) = context.getSharedPreferences("shifttv", Context.MODE_PRIVATE)

    fun favorites(context: Context): List<Station> = runCatching {
        val arr = JSONArray(prefs(context).getString("radio_favorites", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            Station(it.getString("id"), it.getString("name"), it.getString("stream"), it.optString("logo").ifBlank { null }, it.optString("detail"), it.optString("source"))
        }
    }.getOrDefault(emptyList())

    fun isFavorite(context: Context, id: String) = favorites(context).any { it.id == id }

    fun toggleFavorite(context: Context, s: Station) {
        val list = favorites(context).toMutableList()
        if (list.removeAll { it.id == s.id }.not()) list.add(0, s)
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("stream", it.stream).put("logo", it.logo.orEmpty()).put("detail", it.detail).put("source", it.source)) }
        prefs(context).edit().putString("radio_favorites", arr.toString()).apply()
    }
}
