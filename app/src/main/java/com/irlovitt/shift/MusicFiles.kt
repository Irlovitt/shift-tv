package com.irlovitt.shift

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.EnumSet

/** A song file on USB, the TV, or a network share. [uri] is a file path or smb://host/share/path. */
data class Track(val title: String, val uri: String, val album: String)

/** A network folder (Windows, Mac, NAS) shared over SMB. */
data class MusicShare(val name: String, val host: String, val share: String, val path: String, val user: String, val password: String)

/** Finds music files on USB drives, the TV, and network shares, grouped by folder (album). */
object MusicFiles {
    val videoExtensions = setOf("mkv", "mp4", "m4v", "avi", "mov", "webm", "ts", "m2ts", "wmv", "mpg", "mpeg")
    val audioExtensions = setOf("mp3", "flac", "m4a", "aac", "ogg", "oga", "opus", "wav", "wma", "alac", "aiff", "aif")

    private fun prefs(context: Context) = context.getSharedPreferences("shift", Context.MODE_PRIVATE)

    // Shares are kept in Shift's private settings on the TV, passwords encrypted (see Secrets).
    fun shares(context: Context): List<MusicShare> = runCatching {
        val arr = JSONArray(prefs(context).getString("music_shares", "[]"))
        var plainFound = false
        val list = (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            val stored = it.optString("password")
            if (stored.isNotEmpty() && !Secrets.isEncrypted(stored)) plainFound = true
            MusicShare(it.getString("name"), it.getString("host"), it.getString("share"), it.optString("path"), it.optString("user"), Secrets.decrypt(stored).orEmpty())
        }
        // Passwords saved by older versions of Shift get encrypted the first time they're read.
        if (plainFound) saveShares(context, list)
        list
    }.getOrDefault(emptyList())

    fun saveShares(context: Context, list: List<MusicShare>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("name", it.name).put("host", it.host).put("share", it.share).put("path", it.path).put("user", it.user).put("password", Secrets.encrypt(it.password))) }
        prefs(context).edit().putString("music_shares", arr.toString()).apply()
    }

    /** Music on USB drives and in the TV's own Music folder, by folder. Call off the main thread. */
    fun local(context: Context, extensions: Set<String> = audioExtensions, folder: String = "Music"): Map<String, List<Track>> {
        if (!GameLibrary.hasStorageAccess(context)) return emptyMap()
        val roots = GameLibrary.roots(context) + listOf(File(android.os.Environment.getExternalStorageDirectory(), folder)).filter { it.isDirectory }
        val out = LinkedHashMap<String, MutableList<Track>>()
        fun walk(dir: File, depth: Int) {
            if (depth > 6 || out.values.sumOf { it.size } > 20_000) return
            val kids = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: return
            for (f in kids) {
                if (f.name.startsWith(".") || f.name.equals("Android", true)) continue
                if (f.isDirectory) walk(f, depth + 1)
                else if (f.extension.lowercase() in extensions) {
                    out.getOrPut(dir.name) { mutableListOf() } += Track(f.nameWithoutExtension, f.absolutePath, dir.name)
                }
            }
        }
        roots.distinct().forEach { walk(it, 0) }
        return out
    }

    private fun client() = SMBClient(SmbConfig.builder().withSecurityProvider(com.hierynomus.security.bc.BCSecurityProvider()).withTimeout(15, java.util.concurrent.TimeUnit.SECONDS).build())

    private fun <T> withShare(s: MusicShare, block: (DiskShare) -> T): T {
        client().use { c ->
            c.connect(s.host).use { conn ->
                val auth = if (s.user.isBlank()) AuthenticationContext.anonymous()
                else AuthenticationContext(s.user.substringAfter('\\'), s.password.toCharArray(), s.user.substringBefore('\\', ""))
                val session = conn.authenticate(auth)
                (session.connectShare(s.share) as DiskShare).use { return block(it) }
            }
        }
    }

    /** Checks a share's settings. Returns null if it works, or what went wrong. Call off the main thread. */
    fun test(s: MusicShare): String? = runCatching { withShare(s) { it.list(s.path.trim('/', '\\').replace('/', '\\')) }; null }
        .getOrElse { "Couldn't open \\\\${s.host}\\${s.share}: ${it.message ?: it.javaClass.simpleName}" }

    /** Music on a share, by folder. Indexed once and cached for a day. Call off the main thread. */
    fun shareTracks(context: Context, s: MusicShare, refresh: Boolean = false, extensions: Set<String> = audioExtensions, tag: String = "music"): Map<String, List<Track>> {
        val cache = File(File(context.cacheDir, "musicshares").apply { mkdirs() }, "${tag}_${s.host}_${s.share}_${s.path.hashCode()}.json")
        if (!refresh && cache.exists() && System.currentTimeMillis() - cache.lastModified() < 86_400_000L) {
            runCatching { return decode(JSONObject(cache.readText())) }
        }
        val out = LinkedHashMap<String, MutableList<Track>>()
        runCatching {
            withShare(s) { disk ->
                fun walk(path: String, depth: Int) {
                    if (depth > 6 || out.values.sumOf { it.size } > 20_000) return
                    val items = disk.list(path).filter { it.fileName != "." && it.fileName != ".." }.sortedBy { it.fileName.lowercase() }
                    for (i in items) {
                        val child = if (path.isEmpty()) i.fileName else "$path\\${i.fileName}"
                        val isDir = i.fileAttributes and 0x10L != 0L
                        if (isDir) { if (!i.fileName.startsWith(".")) walk(child, depth + 1) }
                        else if (i.fileName.substringAfterLast('.', "").lowercase() in extensions) {
                            val folder = path.substringAfterLast('\\').ifEmpty { s.name }
                            val uri = "smb://${s.host}/${s.share}/" + child.replace('\\', '/').split('/').joinToString("/") { Uri.encode(it) }
                            out.getOrPut(folder) { mutableListOf() } += Track(i.fileName.substringBeforeLast('.'), uri, folder)
                        }
                    }
                }
                walk(s.path.trim('/', '\\').replace('/', '\\'), 0)
            }
        }
        if (out.isNotEmpty()) cache.writeText(encode(out).toString())
        return out
    }

    private fun encode(m: Map<String, List<Track>>) = JSONObject().apply {
        m.forEach { (k, v) -> put(k, JSONArray().apply { v.forEach { put(JSONObject().put("t", it.title).put("u", it.uri)) } }) }
    }

    private fun decode(j: JSONObject): Map<String, List<Track>> = j.keys().asSequence().associateWith { k ->
        val a = j.getJSONArray(k)
        (0 until a.length()).map { a.getJSONObject(it) }.map { Track(it.getString("t"), it.getString("u"), k) }
    }

    /** Files next to an smb:// file whose names start the same (subtitles, for example). Call off the main thread. */
    fun shareSiblings(context: Context, uri: Uri, extensions: Set<String>): List<String> = runCatching {
        val s = shareFor(context, uri) ?: return emptyList()
        val segs = uri.pathSegments.drop(1)
        val dir = segs.dropLast(1).joinToString("\\")
        val base = segs.last().substringBeforeLast('.').lowercase()
        withShare(s) { disk ->
            disk.list(dir).map { it.fileName }.filter { n ->
                n.lowercase().startsWith(base) && n.substringAfterLast('.', "").lowercase() in extensions
            }.map { n -> "smb://${s.host}/${s.share}/" + (segs.dropLast(1) + n).joinToString("/") { Uri.encode(it) } }
        }
    }.getOrDefault(emptyList())

    /** Finds the saved share for an smb:// address so the player can sign in. */
    fun shareFor(context: Context, uri: Uri): MusicShare? = shares(context).firstOrNull {
        it.host.equals(uri.host, true) && uri.pathSegments.firstOrNull().equals(it.share, true)
    }

    /** Lets the player read songs straight from a network share, seeking included. */
    @UnstableApi
    class SmbDataSource(private val context: Context) : BaseDataSource(true) {
        private var client: SMBClient? = null
        private var file: com.hierynomus.smbj.share.File? = null
        private var closers = mutableListOf<AutoCloseable>()
        private var position = 0L
        private var remaining = 0L
        private var uri: Uri? = null

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            uri = dataSpec.uri
            val s = shareFor(context, dataSpec.uri) ?: error("No saved share for ${dataSpec.uri.host}")
            val c = client().also { client = it }
            val conn = c.connect(s.host).also { closers += it }
            val auth = if (s.user.isBlank()) AuthenticationContext.anonymous()
            else AuthenticationContext(s.user.substringAfter('\\'), s.password.toCharArray(), s.user.substringBefore('\\', ""))
            val disk = (conn.authenticate(auth).connectShare(s.share) as DiskShare).also { closers += it }
            val path = dataSpec.uri.pathSegments.drop(1).joinToString("\\")
            val f = disk.openFile(path, EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
            file = f
            val size = f.fileInformation.standardInformation.endOfFile
            position = dataSpec.position
            remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else size - position
            transferStarted(dataSpec)
            return remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining <= 0) return C.RESULT_END_OF_INPUT
            val n = file!!.read(buffer, position, offset, minOf(length.toLong(), remaining).toInt())
            if (n <= 0) return C.RESULT_END_OF_INPUT
            position += n; remaining -= n
            bytesTransferred(n)
            return n
        }

        override fun getUri(): Uri? = uri

        override fun close() {
            runCatching { file?.close() }
            closers.reversed().forEach { runCatching { it.close() } }
            closers.clear()
            runCatching { client?.close() }
            file = null; client = null
            transferEnded()
        }
    }
}

/** A player that reads smb:// songs from shares and everything else as usual. */
@androidx.annotation.OptIn(UnstableApi::class)
fun musicPlayer(context: Context): androidx.media3.exoplayer.ExoPlayer {
    val http = androidx.media3.datasource.DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setUserAgent("Mozilla/5.0 (Linux; Android) Shift-TV")
    val normal = androidx.media3.datasource.DefaultDataSource.Factory(context, http)
    val routing = DataSource.Factory {
        val plain = normal.createDataSource()
        object : DataSource by plain {
            private var active: DataSource = plain
            override fun open(dataSpec: DataSpec): Long {
                active = if (dataSpec.uri.scheme == "smb") MusicFiles.SmbDataSource(context) else plain
                return active.open(dataSpec)
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int) = active.read(buffer, offset, length)
            override fun getUri() = active.uri
            override fun getResponseHeaders() = active.responseHeaders
            override fun close() = active.close()
            override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) = plain.addTransferListener(transferListener)
        }
    }
    return androidx.media3.exoplayer.ExoPlayer.Builder(context)
        .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(routing))
        .build()
}
