package com.irlovitt.shift

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A movie file and the name and year read from its file name. */
data class Movie(val file: Track, val name: String, val year: String?)

/** Poster, description and year for a movie, from Wikipedia. */
data class MovieInfo(val description: String?, val year: String?, val posterUrl: String?)

/**
 * Movies from USB, the TV and network shares. Names come from file names
 * ("The.Matrix.1999.1080p.mkv" → The Matrix, 1999); posters and descriptions from Wikipedia.
 */
object Movies {
    private val junk = Regex("(?i)\\b(2160p|1080p|720p|480p|4k|uhd|hdr10?|dv|bluray|blu-ray|brrip|bdrip|web-?dl|webrip|hdtv|dvdrip|x264|x265|h\\.?264|h\\.?265|hevc|aac|ac3|dts|atmos|remux|proper|repack|extended|unrated|imax|yts|rarbg)\\b.*$")

    fun parse(t: Track): Movie {
        var n = t.title.replace('.', ' ').replace('_', ' ')
        val year = Regex("[(\\[ ]((19|20)\\d{2})[)\\] ]?").find(" $n ")?.groupValues?.get(1)
        if (year != null) n = n.substringBefore(year).trim().trimEnd('(', '[', '-').trim()
        n = n.replace(junk, "").replace(Regex("\\s+"), " ").trim()
        return Movie(t, n.ifEmpty { t.title }, year)
    }

    // TV episodes go to the Shows tab, not Movies.
    fun local(context: Context): List<Movie> =
        MusicFiles.local(context, MusicFiles.videoExtensions, "Movies").values.flatten().filterNot { Shows.isEpisode(it.title) }.map(::parse).sortedBy { it.name.lowercase() }

    fun fromShare(context: Context, s: MusicShare): List<Movie> =
        MusicFiles.shareTracks(context, s, extensions = MusicFiles.videoExtensions, tag = "video").values.flatten().filterNot { Shows.isEpisode(it.title) }.map(::parse).sortedBy { it.name.lowercase() }

    private fun get(url: String): String? = runCatching {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000; readTimeout = 15_000; setRequestProperty("User-Agent", "Shift-TV/1.0 (https://github.com/Irlovitt/shift-tv)")
        }
        if (c.responseCode != 200) null else c.inputStream.use { it.readBytes().decodeToString() }
    }.getOrNull()

    /** Looks the movie up on Wikipedia (film articles), cached on the TV. Call off the main thread. */
    fun info(context: Context, m: Movie, kind: String = "film"): MovieInfo {
        val prefix = if (kind == "film") "movie_" else "show_"
        val f = File(File(context.filesDir, "meta").apply { mkdirs() }, prefix + (m.name + m.year).replace(Regex("[^A-Za-z0-9]"), "_") + ".json")
        val j = if (f.exists()) runCatching { JSONObject(f.readText()) }.getOrNull() else null
        val data = j ?: run {
            val q = URLEncoder.encode("${m.name} ${m.year ?: ""} ${if (kind == "film") "film" else "TV series"}", "UTF-8")
            val search = get("https://en.wikipedia.org/w/rest.php/v1/search/page?limit=5&q=$q")
            val key = search?.let { runCatching { JSONObject(it).getJSONArray("pages") }.getOrNull() }?.let { arr ->
                (0 until arr.length()).map { arr.getJSONObject(it) }
                    .firstOrNull { d -> val desc = d.optString("description"); if (kind == "film") desc.contains("film", true) else desc.contains("television", true) || desc.contains("TV series", true) || desc.contains("sitcom", true) || desc.contains("animated series", true) }?.optString("key")
            }
            val summary = key?.let { get("https://en.wikipedia.org/api/rest_v1/page/summary/" + URLEncoder.encode(it, "UTF-8")) }
            (summary?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()).also { if (search != null) f.writeText(it.toString()) }
        }
        return MovieInfo(
            data.optString("extract").ifBlank { null },
            m.year ?: data.optString("description").let { Regex("\\b(19|20)\\d{2}\\b").find(it)?.value },
            data.optJSONObject("originalimage")?.optString("source") ?: data.optJSONObject("thumbnail")?.optString("source"),
        )
    }

    // Where each movie was left off, so it can carry on.
    private fun prefs(c: Context) = c.getSharedPreferences("shift_resume", Context.MODE_PRIVATE)
    fun resumeAt(c: Context, uri: String) = prefs(c).getLong(uri, 0L)
    fun saveResume(c: Context, uri: String, ms: Long) = prefs(c).edit().putLong(uri, ms).apply()
}
