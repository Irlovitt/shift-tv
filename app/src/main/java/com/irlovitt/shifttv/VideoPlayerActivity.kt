package com.irlovitt.shifttv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

/**
 * Plays a movie inside Shift (USB, TV or network share), with the standard TV controls,
 * and remembers where it was left off.
 */
class VideoPlayerActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private lateinit var uri: String
    // Plex: the item's key, and the server-converted stream to fall back to if the file won't play directly.
    private var plexKey: String? = null
    private val server: MediaServer get() = Servers.of(intent.getStringExtra(EXTRA_SERVER))
    private var fallback: String? = null
    private var triedFallback = false
    private val progress = android.os.Handler(android.os.Looper.getMainLooper())
    private val report = object : Runnable {
        override fun run() {
            val key = plexKey ?: return
            val pos = player.currentPosition; val dur = player.duration.coerceAtLeast(0)
            val state = if (player.isPlaying) "playing" else "paused"
            val srv = server; Thread { runCatching { srv.reportProgress(this@VideoPlayerActivity, key, pos, dur, state) } }.start()
            progress.postDelayed(this, 10_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NowPlaying.pauseForVideo()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        uri = intent.getStringExtra(EXTRA_URI) ?: run { finish(); return }
        plexKey = intent.getStringExtra(EXTRA_PLEX_KEY)
        fallback = intent.getStringExtra(EXTRA_FALLBACK)
        player = musicPlayer(this)
        val view = PlayerView(this).apply {
            this.player = this@VideoPlayerActivity.player
            useController = true
            controllerShowTimeoutMs = 4_000
            keepScreenOn = true
        }
        setContentView(view)
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val fb = fallback
                if (fb != null && !triedFallback) {
                    // The TV can't play this file as-is: ask the server to convert it.
                    triedFallback = true
                    val at = player.currentPosition
                    player.setMediaItem(MediaItem.Builder().setUri(fb).setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8).build())
                    if (at > 0) player.seekTo(at)
                    player.prepare(); player.playWhenReady = true
                    return
                }
                Toast.makeText(this@VideoPlayerActivity, "This video couldn't be played (${error.errorCodeName}).", Toast.LENGTH_LONG).show()
                finish()
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) { Movies.saveResume(this@VideoPlayerActivity, uri, 0); Shows.setWatched(this@VideoPlayerActivity, uri, true); finish() }
            }
        })
        player.setMediaItem(MediaItem.fromUri(uri))
        Tracks.applyPreferences(this, player)
        addSubtitlesLater()
        val resume = when {
            intent.getBooleanExtra(EXTRA_FROM_START, false) -> 0
            plexKey != null -> intent.getLongExtra(EXTRA_OFFSET, 0)
            else -> Movies.resumeAt(this, uri)
        }
        if (plexKey != null) progress.postDelayed(report, 10_000)
        if (resume > 0) player.seekTo(resume)
        player.prepare()
        player.playWhenReady = true
        view.requestFocus()
    }

    /** Looks for subtitle files (beside the video, or kept by Plex) and adds them without restarting playback. */
    private fun addSubtitlesLater() {
        val app = applicationContext
        val key = plexKey
        val srv = server
        Thread {
            val subs = runCatching {
                if (key != null) srv.metadata(app, key)?.subtitles.orEmpty().mapNotNull { (k, lang, codec) ->
                    srv.subtitleUrl(app, k)?.let { url ->
                        MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(url)).setMimeType(Tracks.mime(codec)).setLanguage(lang).build()
                    }
                } else Tracks.sideFiles(app, uri)
            }.getOrDefault(emptyList())
            if (subs.isEmpty()) return@Thread
            runOnUiThread {
                if (isFinishing || !::player.isInitialized) return@runOnUiThread
                val current = player.currentMediaItem ?: return@runOnUiThread
                if (triedFallback) return@runOnUiThread
                val pos = player.currentPosition
                player.setMediaItem(current.buildUpon().setSubtitleConfigurations(subs).build(), pos)
                player.prepare()
            }
        }.start()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_CAPTIONS -> { Tracks.showPicker(this, player); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { player.playWhenReady = !player.playWhenReady; return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { player.seekTo(player.currentPosition + 30_000); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0)); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        if (::player.isInitialized) {
            val pos = player.currentPosition
            val dur = player.duration
            // Near the end counts as watched.
            val done = dur > 0 && pos > dur - 120_000
            progress.removeCallbacks(report)
            plexKey?.let { key ->
                val app = applicationContext
                val srv = server
                Thread { runCatching { srv.reportProgress(app, key, pos, dur, "stopped"); if (done) srv.markWatched(app, key) } }.start()
            }
            Movies.saveResume(this, uri, if (done) 0 else pos)
            if (done) Shows.setWatched(this, uri, true)
            val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { android.net.Uri.parse(uri).lastPathSegment.orEmpty() }
            if (done || pos < 60_000) History.forget(this, "movie:$uri")
            else History.record(this, "movie:$uri", "movie", title, "${pos / 60_000} min in", intent.getStringExtra(EXTRA_ART),
                org.json.JSONObject().put("uri", uri).put("title", title))
            player.release()
        }
        if (!isFinishing) finish()
    }

    companion object {
        private const val EXTRA_URI = "uri"
        private const val EXTRA_FROM_START = "from_start"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_ART = "art"
        private const val EXTRA_PLEX_KEY = "plex_key"
        private const val EXTRA_FALLBACK = "fallback"
        private const val EXTRA_OFFSET = "offset"
        private const val EXTRA_SERVER = "server"

        /** Plays a Plex item: the file directly, with the server's conversion as backup; resumes where Plex says. */
        fun startPlex(context: Context, item: PlexItem, fromStart: Boolean = false) {
            val srv = Servers.of(item.server)
            val direct = srv.directUrl(context, item) ?: srv.transcodeUrl(context, item) ?: return
            context.startActivity(
                Intent(context, VideoPlayerActivity::class.java)
                    .putExtra(EXTRA_URI, direct)
                    .putExtra(EXTRA_FROM_START, fromStart)
                    .putExtra(EXTRA_TITLE, if (item.type == "episode") "${item.grandparentTitle}: ${item.title}" else item.title)
                    .putExtra(EXTRA_ART, srv.image(context, item.thumb, 300, 450))
                    .putExtra(EXTRA_SERVER, srv.id)
                    .putExtra(EXTRA_PLEX_KEY, item.ratingKey)
                    .putExtra(EXTRA_FALLBACK, srv.transcodeUrl(context, item))
                    .putExtra(EXTRA_OFFSET, item.viewOffsetMs)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }

        fun start(context: Context, uri: String, fromStart: Boolean = false, title: String = "", art: String? = null) {
            context.startActivity(
                Intent(context, VideoPlayerActivity::class.java).putExtra(EXTRA_URI, uri).putExtra(EXTRA_FROM_START, fromStart)
                    .putExtra(EXTRA_TITLE, title).putExtra(EXTRA_ART, art)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
