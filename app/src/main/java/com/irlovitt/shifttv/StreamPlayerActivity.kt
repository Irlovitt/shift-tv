package com.irlovitt.shifttv

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

/**
 * Plays free streaming channels inside Shift. Up/Down change channel within the same service,
 * OK shows what's on, Back returns to the guide.
 */
class StreamPlayerActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private lateinit var banner: TextView
    private var index = 0
    private val handler = Handler(Looper.getMainLooper())
    private val hide = Runnable { banner.visibility = View.GONE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NowPlaying.pauseForVideo()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val list = lineup
        index = list.indexOfFirst { it.id == intent.getLongExtra(EXTRA_ID, 0) }.coerceAtLeast(0)
        if (list.isEmpty()) { finish(); return }
        player = freeTvPlayer(this)
        val view = PlayerView(this).apply { useController = false; this.player = this@StreamPlayerActivity.player; keepScreenOn = true }
        banner = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 22f
            setBackgroundColor(0xCC101418.toInt()); setPadding(48, 28, 48, 28)
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(banner, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        })
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                lineup.getOrNull(index)?.stream?.let { FreeTv.markDead(this@StreamPlayerActivity, it) }
                show("This channel isn't playing right now, so Shift TV will hide it for a day. Press Up or Down for another.")
            }
        })
        play()
    }

    private fun play() {
        val c = lineup[index]
        History.record(this, "tv:" + c.stream, "tv", c.name, c.source, c.logoUrl,
            org.json.JSONObject().put("stream", c.stream).put("name", c.name).put("number", c.number).put("source", c.source).put("id", c.id).put("logo", c.logoUrl.orEmpty()))
        player.setMediaItem(freeTvItem(c.stream ?: return))
        player.prepare()
        player.playWhenReady = true
        info(c)
    }

    private fun info(c: TvChannel) {
        val now = System.currentTimeMillis()
        val list = guide[c.id].orEmpty()
        val cur = list.firstOrNull { it.start <= now && it.end > now }
        val next = list.firstOrNull { it.start >= (cur?.end ?: now) }
        val fmt = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
        show(buildString {
            append("${c.number}  ${c.name}  ·  ${c.source}")
            cur?.let { append("\nNow: ${it.title}  (until ${fmt.format(java.util.Date(it.end))})") }
            cur?.description?.let { append("\n${it.take(240)}") }
            next?.let { append("\nNext: ${it.title} at ${fmt.format(java.util.Date(it.start))}") }
        })
    }

    private fun show(text: String) {
        banner.text = text
        banner.visibility = View.VISIBLE
        handler.removeCallbacks(hide)
        handler.postDelayed(hide, 5_000)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { index = (index + 1) % lineup.size; play(); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { index = (index - 1 + lineup.size) % lineup.size; play(); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO -> { info(lineup[index]); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        if (::player.isInitialized) player.release()
        if (!isFinishing) finish()
    }

    companion object {
        private const val EXTRA_ID = "id"
        /** The channels to flip through and their listings, set by the guide before starting. */
        var lineup: List<TvChannel> = emptyList()
        var guide: Map<Long, List<TvProgram>> = emptyMap()

        fun start(context: Context, channel: TvChannel) {
            if (lineup.none { it.id == channel.id }) lineup = listOf(channel)
            context.startActivity(Intent(context, StreamPlayerActivity::class.java).putExtra(EXTRA_ID, channel.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
