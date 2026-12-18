package com.irlovitt.shifttv

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/** Navidrome, Airsonic, Gonic and other Subsonic-compatible music servers. */
object Subsonic : MediaServer {
    override val id = "subsonic"
    override val label = "Navidrome"
    private fun prefs(c: Context) = c.getSharedPreferences("shifttv_subsonic", Context.MODE_PRIVATE)
    private fun url(c: Context) = prefs(c).getString("url", null)
    override fun serverName(c: Context) = prefs(c).getString("name", null)
    override fun isConnected(c: Context) = url(c) != null && prefs(c).contains("pass")
    override fun disconnect(c: Context) { prefs(c).edit().clear().apply(); imageAuth = null }

    // Subsonic signs each request with md5(password + random salt); the password is stored encrypted.
    private fun auth(c: Context, user: String? = prefs(c).getString("user", null), pass: String? = Secrets.decrypt(prefs(c).getString("pass", null))): String {
        val salt = java.util.UUID.randomUUID().toString().take(8)
        val t = MessageDigest.getInstance("MD5").digest(((pass ?: "") + salt).toByteArray()).joinToString("") { "%02x".format(it) }
        return "u=${URLEncoder.encode(user ?: "", "UTF-8")}&t=$t&s=$salt&v=1.16.1&c=ShiftTV&f=json"
    }

    private fun call(c: Context, base: String, method: String, params: String = "", a: String = auth(c)): JSONObject? = runCatching {
        val conn = (URL("${base.trimEnd('/')}/rest/$method?$a$params").openConnection() as HttpURLConnection).apply { connectTimeout = 8_000; readTimeout = 20_000 }
        if (conn.responseCode != 200) return null
        val r = JSONObject(conn.inputStream.use { it.readBytes().decodeToString() }).getJSONObject("subsonic-response")
        if (r.optString("status") != "ok") null else r
    }.getOrNull()

    /** Checks the address and sign-in, and saves them. Call off the main thread. */
    fun signIn(c: Context, typed: String, user: String, pass: String): Boolean {
        val t = typed.trim().trimEnd('/')
        val base = if ("://" in t) t else "http://$t"
        val candidates = if (Regex(":\\d+$").containsMatchIn(base.substringAfter("://"))) listOf(base) else listOf("$base:4533", base)
        for (b in candidates) {
            val r = call(c, b, "ping", a = auth(c, user, pass)) ?: continue
            prefs(c).edit().putString("url", b).putString("user", user).putString("pass", Secrets.encrypt(pass))
                .putString("name", r.optString("type").ifBlank { "Music server" }.replaceFirstChar { it.uppercase() }).apply()
            return true
        }
        return false
    }

    private fun albums(r: JSONObject?) = r?.optJSONObject("albumList2")?.optJSONArray("album")?.let { arr ->
        (0 until arr.length()).map { arr.getJSONObject(it) }.map { a ->
            PlexItem(a.getString("id"), "album", a.optString("name"), a.optString("artist"), null, a.optString("year").ifBlank { null },
                a.optString("coverArt").ifBlank { null }, null, a.optLong("duration") * 1000, 0, false, null, null, a.optString("artist"), null, server = id)
        }
    }.orEmpty()

    override fun sections(c: Context) = listOf(PlexSection("library", "Music", "artist"))
    override fun onDeck(c: Context) = emptyList<PlexItem>()
    override fun recentlyAdded(c: Context, sectionKey: String) = albums(url(c)?.let { call(c, it, "getAlbumList2", "&type=newest&size=30") })
    override fun all(c: Context, sectionKey: String) = albums(url(c)?.let { call(c, it, "getAlbumList2", "&type=alphabeticalByName&size=500") })
    override fun children(c: Context, ratingKey: String): List<PlexItem> {
        val r = url(c)?.let { call(c, it, "getAlbum", "&id=$ratingKey") } ?: return emptyList()
        val songs = r.optJSONObject("album")?.optJSONArray("song") ?: return emptyList()
        return (0 until songs.length()).map { songs.getJSONObject(it) }.map { s ->
            PlexItem(s.getString("id"), "track", s.optString("title"), s.optString("artist"), null, null, s.optString("coverArt").ifBlank { null },
                null, s.optLong("duration") * 1000, 0, false, s.getString("id"), s.optString("album"), s.optString("artist"), s.optInt("track").takeIf { it > 0 }, server = id)
        }
    }
    override fun metadata(c: Context, ratingKey: String): PlexItem? = null
    // Picture addresses keep one signature so the picture cache recognizes them.
    @Volatile private var imageAuth: String? = null
    override fun image(c: Context, path: String?, w: Int, h: Int) = path?.let { p ->
        url(c)?.let { "$it/rest/getCoverArt?${imageAuth ?: auth(c).also { a -> imageAuth = a }}&id=$p&size=${maxOf(w, h)}" }
    }
    override fun directUrl(c: Context, item: PlexItem) = url(c)?.let { "$it/rest/stream?${auth(c)}&id=${item.ratingKey}" }
    override fun transcodeUrl(c: Context, item: PlexItem): String? = null
    override fun reportProgress(c: Context, ratingKey: String, positionMs: Long, durationMs: Long, state: String) {}
    override fun markWatched(c: Context, ratingKey: String) { url(c)?.let { call(c, it, "scrobble", "&id=$ratingKey") } }
    override fun subtitleUrl(c: Context, key: String): String? = null
}
