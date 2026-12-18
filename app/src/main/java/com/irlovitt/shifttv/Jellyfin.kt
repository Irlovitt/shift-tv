package com.irlovitt.shifttv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder

/**
 * Jellyfin and Emby (they share most of their API). Sign in with Quick Connect (Jellyfin) or a
 * username and password; the access token is stored encrypted, the password never is.
 */
class Jellyfin(override val id: String, override val label: String) : MediaServer {
    private fun prefs(c: Context) = c.getSharedPreferences("shifttv_$id", Context.MODE_PRIVATE)
    @Volatile private var tokenCache: String? = null

    fun url(c: Context) = prefs(c).getString("url", null)
    private fun token(c: Context): String? = tokenCache ?: Secrets.decrypt(prefs(c).getString("token", null)).also { tokenCache = it }
    private fun user(c: Context) = prefs(c).getString("user", null)
    override fun serverName(c: Context) = prefs(c).getString("name", null)
    override fun isConnected(c: Context) = url(c) != null && user(c) != null && prefs(c).contains("token")
    override fun disconnect(c: Context) { prefs(c).edit().clear().apply(); tokenCache = null }

    private fun authHeader(c: Context, tok: String? = token(c)) =
        "MediaBrowser Client=\"Shift TV\", Device=\"Fire TV\", DeviceId=\"${Plex.clientId(c)}\", Version=\"${Updater.installedVersionCode(c)}\"" +
            (tok?.let { ", Token=\"$it\"" } ?: "")

    private fun call(c: Context, base: String, path: String, method: String = "GET", body: JSONObject? = null, tok: String? = token(c), timeout: Int = 15_000): String? = runCatching {
        val conn = (URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = timeout; readTimeout = timeout
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", authHeader(c, tok))
            setRequestProperty("X-Emby-Authorization", authHeader(c, tok))
            tok?.let { setRequestProperty("X-Emby-Token", it) }
            if (body != null) { doOutput = true; setRequestProperty("Content-Type", "application/json"); outputStream.use { it.write(body.toString().toByteArray()) } }
            else if (method == "POST") { doOutput = true; outputStream.use { } }
        }
        if (conn.responseCode !in 200..299) null else conn.inputStream.use { it.readBytes().decodeToString() }
    }.getOrNull()

    private fun get(c: Context, path: String) = url(c)?.let { call(c, it, path) }

    // Finding and signing in

    data class Found(val name: String, val address: String)

    /** Asks the home network which servers of this kind are there (they answer on port 7359). Call off the main thread. */
    fun discover(): List<Found> = runCatching {
        DatagramSocket().use { s ->
            s.broadcast = true; s.soTimeout = 1500
            val msg = (if (id == "emby") "who is EmbyServer?" else "who is JellyfinServer?").toByteArray()
            s.send(DatagramPacket(msg, msg.size, InetAddress.getByName("255.255.255.255"), 7359))
            val out = mutableListOf<Found>()
            val buf = ByteArray(4096)
            repeat(8) {
                val p = DatagramPacket(buf, buf.size)
                runCatching { s.receive(p) }.getOrNull() ?: return@repeat
                runCatching { JSONObject(String(p.data, 0, p.length)) }.getOrNull()?.let { j ->
                    out += Found(j.optString("Name", label), j.optString("Address"))
                }
            }
            out.distinctBy { it.address }
        }
    }.getOrDefault(emptyList())

    /** Normalizes what was typed ("192.168.1.5" → "http://192.168.1.5:8096") and checks it answers. Returns the address and server name. */
    fun check(c: Context, typed: String): Pair<String, String>? {
        val t = typed.trim().trimEnd('/')
        val withScheme = if ("://" in t) t else "http://$t"
        val candidates = if (Regex(":\\d+$").containsMatchIn(withScheme.substringAfter("://"))) listOf(withScheme) else listOf("$withScheme:8096", withScheme)
        for (base in candidates) {
            for (prefix in listOf("", "/emby", "/jellyfin")) {
                val info = call(c, base + prefix, "/System/Info/Public", tok = null, timeout = 5_000) ?: continue
                val j = runCatching { JSONObject(info) }.getOrNull() ?: continue
                return (base + prefix) to j.optString("ServerName", label)
            }
        }
        return null
    }

    private fun save(c: Context, base: String, name: String, auth: String?): Boolean {
        val j = auth?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return false
        val tok = j.optString("AccessToken").ifBlank { return false }
        val uid = j.optJSONObject("User")?.optString("Id")?.ifBlank { null } ?: return false
        prefs(c).edit().putString("url", base).putString("name", name).putString("user", uid).putString("token", Secrets.encrypt(tok)).apply()
        tokenCache = tok
        return true
    }

    fun signIn(c: Context, base: String, name: String, username: String, password: String): Boolean =
        save(c, base, name, call(c, base, "/Users/AuthenticateByName", "POST", JSONObject().put("Username", username).put("Pw", password), tok = null))

    /** Starts Jellyfin Quick Connect: returns (secret, code to approve in Jellyfin), or null if it's off. */
    fun quickConnectStart(c: Context, base: String): Pair<String, String>? {
        val r = call(c, base, "/QuickConnect/Initiate", "POST", tok = null) ?: call(c, base, "/QuickConnect/Initiate", tok = null) ?: return null
        val j = JSONObject(r)
        return j.getString("Secret") to j.getString("Code")
    }

    /** True once the code has been approved and sign-in finished. */
    fun quickConnectCheck(c: Context, base: String, name: String, secret: String): Boolean {
        val r = call(c, base, "/QuickConnect/Connect?secret=$secret", tok = null) ?: return false
        if (!JSONObject(r).optBoolean("Authenticated")) return false
        return save(c, base, name, call(c, base, "/Users/AuthenticateWithQuickConnect", "POST", JSONObject().put("Secret", secret), tok = null))
    }

    // Library

    private val fields = "Fields=Overview,ProductionYear,MediaStreams,MediaSources&EnableImageTypes=Primary,Backdrop"

    private fun map(j: JSONObject): PlexItem {
        val type = when (j.optString("Type")) {
            "Movie" -> "movie"; "Series" -> "show"; "Season" -> "season"; "Episode" -> "episode"
            "MusicArtist" -> "artist"; "MusicAlbum" -> "album"; "Audio" -> "track"; else -> j.optString("Type").lowercase()
        }
        val ud = j.optJSONObject("UserData")
        val idv = j.getString("Id")
        val subs = j.optJSONArray("MediaStreams")?.let { st ->
            val source = j.optJSONArray("MediaSources")?.optJSONObject(0)?.optString("Id") ?: idv
            (0 until st.length()).map { st.getJSONObject(it) }.filter { it.optString("Type") == "Subtitle" && it.optBoolean("IsExternal") }.map {
                val codec = it.optString("Codec", "srt").let { c -> if (c == "subrip") "srt" else c }
                Triple("/Videos/$idv/$source/Subtitles/${it.optInt("Index")}/Stream.$codec", it.optString("Language", "und"), codec)
            }
        }.orEmpty()
        return PlexItem(
            ratingKey = idv,
            type = type,
            title = j.optString("Name"),
            subtitle = when (type) {
                "episode" -> "${j.optString("SeriesName")} · S${j.optInt("ParentIndexNumber")} E${j.optInt("IndexNumber")}"
                "album" -> j.optString("AlbumArtist")
                else -> j.optString("ProductionYear").takeIf { it != "0" }.orEmpty()
            },
            summary = j.optString("Overview").ifBlank { null },
            year = j.optString("ProductionYear").takeIf { it.isNotBlank() && it != "0" },
            thumb = if (type == "episode") j.optString("SeriesId").ifBlank { idv } else idv,
            art = if ((j.optJSONArray("BackdropImageTags")?.length() ?: 0) > 0) "$idv|Backdrop" else null,
            durationMs = j.optLong("RunTimeTicks") / 10_000,
            viewOffsetMs = (ud?.optLong("PlaybackPositionTicks") ?: 0) / 10_000,
            watched = ud?.optBoolean("Played") == true,
            partKey = idv,
            parentTitle = j.optString("SeasonName").ifBlank { null },
            grandparentTitle = j.optString("SeriesName").ifBlank { null },
            index = j.optInt("IndexNumber").takeIf { it > 0 },
            subtitles = subs,
            server = id,
        )
    }

    private fun list(body: String?): List<PlexItem> {
        val b = body ?: return emptyList()
        val arr = if (b.trimStart().startsWith("[")) JSONArray(b) else JSONObject(b).optJSONArray("Items") ?: JSONArray()
        return (0 until arr.length()).map { map(arr.getJSONObject(it)) }
    }

    override fun sections(c: Context): List<PlexSection> {
        val j = get(c, "/Users/${user(c)}/Views")?.let { runCatching { JSONObject(it).getJSONArray("Items") }.getOrNull() } ?: return emptyList()
        return (0 until j.length()).map { j.getJSONObject(it) }.mapNotNull {
            val type = when (it.optString("CollectionType")) { "movies" -> "movie"; "tvshows" -> "show"; "music" -> "artist"; else -> return@mapNotNull null }
            PlexSection(it.getString("Id"), it.optString("Name"), type)
        }
    }

    override fun onDeck(c: Context): List<PlexItem> {
        val resume = list(get(c, "/Users/${user(c)}/Items/Resume?Limit=20&MediaTypes=Video&$fields"))
        val next = list(get(c, "/Shows/NextUp?UserId=${user(c)}&Limit=20&$fields"))
        return (resume + next).distinctBy { it.ratingKey }
    }

    override fun recentlyAdded(c: Context, sectionKey: String) = list(get(c, "/Users/${user(c)}/Items/Latest?ParentId=$sectionKey&Limit=30&$fields"))

    override fun all(c: Context, sectionKey: String): List<PlexItem> {
        val types = "Movie,Series,MusicAlbum"
        return list(get(c, "/Users/${user(c)}/Items?ParentId=$sectionKey&Recursive=true&IncludeItemTypes=$types&SortBy=SortName&Limit=500&$fields"))
    }

    override fun children(c: Context, ratingKey: String): List<PlexItem> {
        val parent = metadata(c, ratingKey) ?: return emptyList()
        return when (parent.type) {
            "show" -> list(get(c, "/Shows/$ratingKey/Seasons?UserId=${user(c)}&$fields"))
            "season" -> list(get(c, "/Users/${user(c)}/Items?ParentId=$ratingKey&SortBy=IndexNumber&$fields"))
            "artist" -> list(get(c, "/Users/${user(c)}/Items?ArtistIds=$ratingKey&IncludeItemTypes=MusicAlbum&Recursive=true&SortBy=ProductionYear,SortName&$fields"))
            else -> list(get(c, "/Users/${user(c)}/Items?ParentId=$ratingKey&SortBy=ParentIndexNumber,IndexNumber,SortName&$fields"))
        }
    }

    override fun metadata(c: Context, ratingKey: String) = get(c, "/Users/${user(c)}/Items/$ratingKey")?.let { runCatching { map(JSONObject(it)) }.getOrNull() }

    override fun image(c: Context, path: String?, w: Int, h: Int): String? {
        val base = url(c) ?: return null
        val p = path ?: return null
        val (item, kind) = if ('|' in p) p.substringBefore('|') to p.substringAfter('|') else p to "Primary"
        return "$base/Items/$item/Images/$kind?maxWidth=$w&maxHeight=$h&quality=90"
    }

    override fun directUrl(c: Context, item: PlexItem): String? {
        val base = url(c) ?: return null
        val kind = if (item.type == "track") "Audio" else "Videos"
        return "$base/$kind/${item.ratingKey}/stream?static=true&api_key=${token(c)}"
    }

    override fun transcodeUrl(c: Context, item: PlexItem): String? {
        val base = url(c) ?: return null
        return "$base/Videos/${item.ratingKey}/master.m3u8?MediaSourceId=${item.ratingKey}&DeviceId=${URLEncoder.encode(Plex.clientId(c), "UTF-8")}" +
            "&VideoCodec=h264,hevc&AudioCodec=aac,ac3,eac3&MaxStreamingBitrate=40000000&api_key=${token(c)}"
    }

    override fun reportProgress(c: Context, ratingKey: String, positionMs: Long, durationMs: Long, state: String) {
        val base = url(c) ?: return
        val body = JSONObject().put("ItemId", ratingKey).put("PositionTicks", positionMs * 10_000).put("IsPaused", state == "paused")
        call(c, base, if (state == "stopped") "/Sessions/Playing/Stopped" else "/Sessions/Playing/Progress", "POST", body, timeout = 5_000)
    }

    override fun markWatched(c: Context, ratingKey: String) {
        val base = url(c) ?: return
        call(c, base, "/Users/${user(c)}/PlayedItems/$ratingKey", "POST", timeout = 5_000)
    }

    override fun subtitleUrl(c: Context, key: String): String? = url(c)?.let { "$it$key?api_key=${token(c)}" }
}
