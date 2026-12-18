package com.irlovitt.shifttv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/** Something in a Plex library: a movie, show, season, episode, artist, album or track. */
data class PlexItem(
    val ratingKey: String,
    val type: String,
    val title: String,
    val subtitle: String,
    val summary: String?,
    val year: String?,
    val thumb: String?,
    val art: String?,
    val durationMs: Long,
    val viewOffsetMs: Long,
    val watched: Boolean,
    val partKey: String?,
    val parentTitle: String?,
    val grandparentTitle: String?,
    val index: Int?,
    /** Subtitle files Plex keeps beside the video: (address, language, format). */
    val subtitles: List<Triple<String, String, String>> = emptyList(),
    /** Which server it came from: "plex", "jellyfin" or "emby". */
    val server: String = "plex",
)

/** A Plex library section (Movies, TV Shows, Music). */
data class PlexSection(val key: String, val title: String, val type: String)

/**
 * Plex inside Shift: sign in with a code at plex.tv/link, pick a server, then browse and play.
 * The token stays in Shift's private settings on the TV.
 */
object Plex : MediaServer {
    override val id = "plex"
    override val label = "Plex"
    private const val PRODUCT = "Shift TV"

    private fun prefs(c: Context) = c.getSharedPreferences("shifttv_plex", Context.MODE_PRIVATE)

    fun clientId(c: Context): String = prefs(c).getString("client_id", null)
        ?: UUID.randomUUID().toString().also { prefs(c).edit().putString("client_id", it).apply() }

    // Sign-in tokens are stored encrypted (see Secrets).
    // Decrypted once and kept in memory: the secure chip is slow to ask for every poster.
    @Volatile private var cache: Pair<String?, String?>? = null
    private fun tokens(c: Context): Pair<String?, String?> = cache ?: (Secrets.decrypt(prefs(c).getString("token", null)) to
        Secrets.decrypt(prefs(c).getString("server_token", null))).also { cache = it }
    fun token(c: Context) = tokens(c).first
    fun server(c: Context) = prefs(c).getString("server_uri", null)
    override fun serverName(c: Context) = prefs(c).getString("server_name", null)
    private fun serverToken(c: Context) = tokens(c).second ?: token(c)
    override fun isConnected(c: Context) = server(c) != null && serverToken(c) != null

    override fun disconnect(c: Context) = prefs(c).edit().remove("token").remove("server_uri").remove("server_name").remove("server_token").apply().also { cache = null }

    private fun headers(c: Context, conn: HttpURLConnection, tok: String?) {
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("X-Plex-Product", PRODUCT)
        conn.setRequestProperty("X-Plex-Version", Updater.installedVersionCode(c).toString())
        conn.setRequestProperty("X-Plex-Client-Identifier", clientId(c))
        conn.setRequestProperty("X-Plex-Platform", "Android")
        conn.setRequestProperty("X-Plex-Device", "Fire TV")
        conn.setRequestProperty("X-Plex-Device-Name", "Shift TV")
        tok?.let { conn.setRequestProperty("X-Plex-Token", it) }
    }

    private fun request(c: Context, url: String, method: String = "GET", tok: String? = null, timeout: Int = 15_000): String? = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = timeout; readTimeout = timeout
            headers(c, this, tok)
            if (method == "POST" || method == "PUT") { doOutput = true; outputStream.use { } }
        }
        if (conn.responseCode !in 200..299) null else conn.inputStream.use { it.readBytes().decodeToString() }
    }.getOrNull()

    // Sign-in

    /** Starts sign-in: returns (pin id, 4-character code for plex.tv/link). Call off the main thread. */
    fun startSignIn(c: Context): Pair<Long, String>? {
        val body = request(c, "https://plex.tv/api/v2/pins?strong=false", "POST") ?: return null
        val j = JSONObject(body)
        return j.getLong("id") to j.getString("code")
    }

    /** The account token once the code has been entered at plex.tv/link, else null. Call off the main thread. */
    fun checkSignIn(c: Context, pinId: Long): String? {
        val body = request(c, "https://plex.tv/api/v2/pins/$pinId") ?: return null
        val tok = JSONObject(body).optString("authToken").takeIf { it.isNotBlank() && it != "null" } ?: return null
        prefs(c).edit().putString("token", Secrets.encrypt(tok)).apply(); cache = null
        return tok
    }

    /** A Plex Media Server on the account, with addresses to try (local first). */
    data class Server(val name: String, val accessToken: String, val uris: List<String>)

    fun servers(c: Context): List<Server> {
        val body = request(c, "https://plex.tv/api/v2/resources?includeHttps=1&includeRelay=1", tok = token(c)) ?: return emptyList()
        val arr = JSONArray(body)
        return (0 until arr.length()).map { arr.getJSONObject(it) }.filter { it.optString("provides").contains("server") }.map { r ->
            val conns = r.optJSONArray("connections") ?: JSONArray()
            val list = (0 until conns.length()).map { conns.getJSONObject(it) }
                .sortedBy { (if (it.optBoolean("local")) 0 else 2) + (if (it.optBoolean("relay")) 1 else 0) }
                .map { it.getString("uri") }
            Server(r.optString("name"), r.optString("accessToken").ifBlank { token(c).orEmpty() }, list)
        }
    }

    /** Picks the first address of [s] that answers, and saves it. Returns false if none do. Call off the main thread. */
    fun choose(c: Context, s: Server): Boolean {
        val uri = s.uris.firstOrNull { u -> request(c, "$u/identity", tok = s.accessToken, timeout = 5_000) != null } ?: return false
        prefs(c).edit().putString("server_uri", uri).putString("server_name", s.name).putString("server_token", Secrets.encrypt(s.accessToken)).apply(); cache = null
        return true
    }

    // Library

    private fun get(c: Context, path: String): JSONObject? {
        val base = server(c) ?: return null
        val body = request(c, base + path, tok = serverToken(c)) ?: return null
        return runCatching { JSONObject(body).getJSONObject("MediaContainer") }.getOrNull()
    }

    override fun sections(c: Context): List<PlexSection> {
        val mc = get(c, "/library/sections") ?: return emptyList()
        val arr = mc.optJSONArray("Directory") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { PlexSection(it.getString("key"), it.optString("title"), it.optString("type")) }
    }

    private fun items(mc: JSONObject?): List<PlexItem> {
        val arr = mc?.optJSONArray("Metadata") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { m ->
            val part = m.optJSONArray("Media")?.optJSONObject(0)?.optJSONArray("Part")?.optJSONObject(0)
            val type = m.optString("type")
            PlexItem(
                ratingKey = m.optString("ratingKey"),
                type = type,
                title = m.optString("title"),
                subtitle = when (type) {
                    "episode" -> "${m.optString("grandparentTitle")} · S${m.optInt("parentIndex")} E${m.optInt("index")}"
                    "season" -> m.optString("parentTitle")
                    "album" -> m.optString("parentTitle")
                    "track" -> m.optString("grandparentTitle")
                    else -> m.optString("year")
                },
                summary = m.optString("summary").ifBlank { null },
                year = m.optString("year").ifBlank { null },
                thumb = (if (type == "episode") m.optString("grandparentThumb").ifBlank { m.optString("thumb") } else m.optString("thumb")).ifBlank { null },
                art = m.optString("art").ifBlank { null },
                durationMs = m.optLong("duration"),
                viewOffsetMs = m.optLong("viewOffset"),
                watched = m.optInt("viewCount") > 0,
                partKey = part?.optString("key")?.ifBlank { null },
                parentTitle = m.optString("parentTitle").ifBlank { null },
                grandparentTitle = m.optString("grandparentTitle").ifBlank { null },
                index = m.optInt("index").takeIf { it > 0 },
                subtitles = part?.optJSONArray("Stream")?.let { st ->
                    (0 until st.length()).map { st.getJSONObject(it) }
                        .filter { it.optInt("streamType") == 3 && it.optString("key").isNotBlank() }
                        .map { Triple(it.getString("key"), it.optString("languageCode").ifBlank { it.optString("language", "und") }, it.optString("codec")) }
                }.orEmpty(),
            )
        }
    }

    override fun onDeck(c: Context) = items(get(c, "/library/onDeck"))
    override fun recentlyAdded(c: Context, sectionKey: String) = items(get(c, "/library/sections/$sectionKey/recentlyAdded?X-Plex-Container-Start=0&X-Plex-Container-Size=30"))
    override fun all(c: Context, sectionKey: String) = items(get(c, "/library/sections/$sectionKey/all"))
    override fun children(c: Context, ratingKey: String) = items(get(c, "/library/metadata/$ratingKey/children"))
    override fun metadata(c: Context, ratingKey: String) = items(get(c, "/library/metadata/$ratingKey")).firstOrNull()

    /** A small poster through the server's image resizer, so it loads fast. */
    override fun image(c: Context, path: String?, w: Int, h: Int): String? {
        val base = server(c) ?: return null
        val p = path ?: return null
        return "$base/photo/:/transcode?width=$w&height=$h&minSize=1&upscale=1&url=${URLEncoder.encode(p, "UTF-8")}&X-Plex-Token=${serverToken(c)}"
    }

    /** A Plex subtitle file's full address. */
    override fun subtitleUrl(c: Context, key: String): String? = server(c)?.let { "$it$key${if ('?' in key) '&' else '?'}X-Plex-Token=${serverToken(c)}" }

    /** The file itself, for direct play. */
    override fun directUrl(c: Context, item: PlexItem): String? {
        val base = server(c) ?: return null
        val key = item.partKey ?: return null
        return "$base$key?X-Plex-Token=${serverToken(c)}"
    }

    /** The server converts the video to a stream the TV can play, for files it can't play directly. */
    override fun transcodeUrl(c: Context, item: PlexItem): String? {
        val base = server(c) ?: return null
        val q = listOf(
            "path" to "/library/metadata/${item.ratingKey}", "protocol" to "hls", "mediaIndex" to "0", "partIndex" to "0",
            "directPlay" to "0", "directStream" to "1", "fastSeek" to "1", "offset" to (item.viewOffsetMs / 1000).toString(),
            "X-Plex-Token" to serverToken(c).orEmpty(), "X-Plex-Client-Identifier" to clientId(c), "X-Plex-Product" to PRODUCT,
            "X-Plex-Platform" to "Android", "session" to clientId(c),
        ).joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }
        return "$base/video/:/transcode/universal/start.m3u8?$q"
    }

    /** Tells Plex where playback is, so resume points match the Plex apps. Call off the main thread. */
    override fun reportProgress(c: Context, ratingKey: String, positionMs: Long, durationMs: Long, state: String) {
        val base = server(c) ?: return
        request(c, "$base/:/timeline?ratingKey=$ratingKey&key=%2Flibrary%2Fmetadata%2F$ratingKey&state=$state&time=$positionMs&duration=$durationMs", tok = serverToken(c), timeout = 5_000)
    }

    override fun markWatched(c: Context, ratingKey: String) {
        val base = server(c) ?: return
        request(c, "$base/:/scrobble?identifier=com.plexapp.plugins.library&key=$ratingKey", tok = serverToken(c), timeout = 5_000)
    }
}
