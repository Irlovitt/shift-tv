package com.irlovitt.shift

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NowPlaying.pauseForVideo()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        uri = intent.getStringExtra(EXTRA_URI) ?: run { finish(); return }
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
                Toast.makeText(this@VideoPlayerActivity, "This video couldn't be played (${error.errorCodeName}).", Toast.LENGTH_LONG).show()
                finish()
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) { Movies.saveResume(this@VideoPlayerActivity, uri, 0); finish() }
            }
        })
        player.setMediaItem(MediaItem.fromUri(uri))
        val resume = if (intent.getBooleanExtra(EXTRA_FROM_START, false)) 0 else Movies.resumeAt(this, uri)
        if (resume > 0) player.seekTo(resume)
        player.prepare()
        player.playWhenReady = true
        view.requestFocus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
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
            Movies.saveResume(this, uri, if (done) 0 else pos)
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

        fun start(context: Context, uri: String, fromStart: Boolean = false, title: String = "", art: String? = null) {
            context.startActivity(
                Intent(context, VideoPlayerActivity::class.java).putExtra(EXTRA_URI, uri).putExtra(EXTRA_FROM_START, fromStart)
                    .putExtra(EXTRA_TITLE, title).putExtra(EXTRA_ART, art)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
