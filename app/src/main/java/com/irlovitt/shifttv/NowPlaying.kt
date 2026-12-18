package com.irlovitt.shifttv

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * The one music player for all of Shift. It keeps playing after the player screen closes, shows
 * in the top bar, and pauses when a video, game or TV channel starts.
 */
object NowPlaying {
    enum class Kind { Radio, Tracks }

    var kind by mutableStateOf<Kind?>(null)
        private set
    var title by mutableStateOf("")
        internal set
    var subtitle by mutableStateOf<String?>(null)
        internal set
    var isPlaying by mutableStateOf(false)
        private set
    /** "Connecting…", or what went wrong; null while playing normally. */
    var status by mutableStateOf<String?>(null)
        private set
    private var triedFallback = false
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    var stations: List<Station> = emptyList()
        private set
    var tracks: List<Track> = emptyList()
        private set
    var index by mutableStateOf(0)
        internal set

    private var player: ExoPlayer? = null

    fun player(context: Context): ExoPlayer = player ?: musicPlayer(context.applicationContext).also { p ->
        player = p
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing; if (playing) status = null }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_BUFFERING && !p.isPlaying) status = "Connecting\u2026"
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val s = stations.getOrNull(index)
                if (kind == Kind.Radio && !triedFallback && s?.fallback != null) {
                    triedFallback = true
                    status = "Trying another connection\u2026"
                    load(p, s.fallback)
                } else {
                    status = if (kind == Kind.Radio) "This station isn't playing right now. Press Up or Down for another." else "Couldn't play this file."
                }
            }
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                if (kind == Kind.Tracks) {
                    index = p.currentMediaItemIndex
                    tracks.getOrNull(index)?.let { title = it.title; subtitle = it.album }
                }
            }
            override fun onMediaMetadataChanged(m: MediaMetadata) {
                when (kind) {
                    // Stations send the current song as the stream title.
                    Kind.Radio -> subtitle = (m.title ?: m.station)?.toString()?.takeIf { it.isNotBlank() } ?: stations.getOrNull(index)?.detail
                    Kind.Tracks -> {
                        m.title?.toString()?.takeIf { it.isNotBlank() }?.let { title = it }
                        listOfNotNull(m.artist, m.albumTitle).joinToString(" · ").ifBlank { null }?.let { subtitle = it }
                    }
                    null -> {}
                }
            }
        })
    }

    private fun startService(context: Context) =
        runCatching { context.startService(Intent(context, PlaybackService::class.java)) }

    fun playStation(context: Context, row: List<Station>, at: Int) {
        stations = row; index = at; kind = Kind.Radio
        val s = row[at]
        title = s.name; subtitle = s.detail
        History.record(context, "radio:" + s.id, "radio", s.name, s.source, s.logo,
            org.json.JSONObject().put("id", s.id).put("name", s.name).put("stream", s.stream).put("logo", s.logo.orEmpty()).put("detail", s.detail).put("source", s.source).put("fallback", s.fallback.orEmpty()))
        triedFallback = false
        status = "Connecting\u2026"
        val p = player(context)
        p.stop()
        load(p, s.stream)
        startService(context)
    }

    /** Reads playlist files on a background thread, then plays the stream they point to. */
    private fun load(p: ExoPlayer, url: String) {
        val want = index
        Thread {
            val real = runCatching { Radio.resolve(url) }.getOrDefault(url)
            main.post {
                if (index != want || kind != Kind.Radio) return@post
                p.setMediaItem(MediaItem.fromUri(real))
                p.prepare(); p.playWhenReady = true
            }
        }.start()
    }

    fun stepStation(context: Context, delta: Int) {
        if (kind != Kind.Radio || stations.isEmpty()) return
        playStation(context, stations, (index + delta + stations.size) % stations.size)
    }

    fun playTracks(context: Context, list: List<Track>, at: Int) {
        tracks = list; index = at; kind = Kind.Tracks
        val album = list.firstOrNull()?.album.orEmpty()
        History.record(context, "album:" + album + list.firstOrNull()?.uri, "album", album.ifBlank { "Music" }, "${list.size} songs", null,
            org.json.JSONObject().put("tracks", org.json.JSONArray().apply { list.take(300).forEach { put(org.json.JSONObject().put("t", it.title).put("u", it.uri).put("a", it.album)) } }))
        title = list[at].title; subtitle = list[at].album
        val p = player(context)
        p.setMediaItems(list.map { MediaItem.Builder().setUri(it.uri).setMediaId(it.uri).build() }, at, 0)
        p.prepare(); p.playWhenReady = true
        startService(context)
    }

    fun toggle() { player?.let { it.playWhenReady = !it.playWhenReady } }

    /** Video, games and TV take over the speakers. */
    fun pauseForVideo() { player?.playWhenReady = false }

    fun stop(context: Context) {
        player?.stop()
        player?.clearMediaItems()
        kind = null; title = ""; subtitle = null; status = null
        runCatching { context.stopService(Intent(context, PlaybackService::class.java)) }
    }

    /** Opens the right player screen for what's playing. */
    fun open(context: Context) {
        val target = when (kind) {
            Kind.Radio -> RadioPlayerActivity::class.java
            Kind.Tracks -> MusicPlayerActivity::class.java
            null -> return
        }
        context.startActivity(Intent(context, target).putExtra("resume", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Keeps music playing with Shift in the background and adds standard media controls. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        session = MediaSession.Builder(this, NowPlaying.player(this)).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        session?.release()
        session = null
        super.onDestroy()
    }
}
