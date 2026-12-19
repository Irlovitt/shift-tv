package com.irlovitt.shifttv

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.tv.TvContract
import android.media.tv.TvView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

/**
 * Plays antenna TV inside Shift with Android's TV view. Up/Down or Channel +/- change channel,
 * OK shows what's on, Back returns to the guide. Falls back to Fire TV's player if the tuner refuses.
 */
class LiveTvActivity : ComponentActivity() {
    private lateinit var tv: TvView
    private lateinit var banner: TextView
    private var channels: List<TvChannel> = emptyList()
    private var programs: Map<Long, List<TvProgram>> = emptyMap()
    private var index = 0
    private val handler = Handler(Looper.getMainLooper())
    private val hideBanner = Runnable { banner.visibility = android.view.View.GONE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NowPlaying.pauseForVideo()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        tv = TvView(this)
        banner = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 22f
            setBackgroundColor(0xCC101418.toInt())
            setPadding(48, 28, 48, 28)
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(tv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(banner, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        })
        // Passthrough: the antenna tuner itself, in Shift TV's own player. Keys (numbers, channel
        // up/down) go to the tuner, which picks the channel; Shift TV can't read its channel list.
        val passthrough = intent.getStringExtra(EXTRA_PASSTHROUGH)
        if (passthrough != null) {
            this.passthrough = true
            tv.setCallback(object : TvView.TvInputCallback() {
                override fun onConnectionFailed(inputId: String) { status = "couldn't connect to the tuner"; showBanner("Couldn't connect to the antenna tuner.") }
                override fun onDisconnected(inputId: String) { status = "tuner disconnected" }
                override fun onVideoAvailable(inputId: String) { status = "picture on"; showBanner("Antenna") }
                override fun onVideoUnavailable(inputId: String, reason: Int) { status = "no picture (reason $reason)"; showBanner("No picture yet (reason $reason)") }
            })
            status = "tuning"
            runCatching { tv.tune(passthrough, TvContract.buildChannelUriForPassthroughInput(passthrough)) }
                .onFailure { status = "tune failed: ${it.javaClass.simpleName}"; showBanner("The tuner couldn't be opened here.") }
            return
        }
        tv.setCallback(object : TvView.TvInputCallback() {
            override fun onConnectionFailed(inputId: String) = fallBack()
            override fun onDisconnected(inputId: String) = fallBack()
            override fun onVideoUnavailable(inputId: String, reason: Int) {
                if (reason == android.media.tv.TvInputManager.VIDEO_UNAVAILABLE_REASON_WEAK_SIGNAL) {
                    showBanner("Weak signal on this channel. Adjusting the antenna may help.")
                }
            }
        })

        val startId = intent.getLongExtra(EXTRA_CHANNEL_ID, -1)
        val inputId = intent.getStringExtra(EXTRA_INPUT_ID).orEmpty()
        tune(inputId, startId, intent.getStringExtra(EXTRA_NAME).orEmpty())
        thread {
            val list = LiveTv.channels(this).filter { it.source == LiveTv.FIRE_TV || it.appLink == null }
            val progs = LiveTv.programs(this, 2)
            runOnUiThread {
                channels = list
                programs = progs
                index = list.indexOfFirst { it.id == startId }.coerceAtLeast(0)
                list.getOrNull(index)?.let { showInfo(it) }
            }
        }
    }

    private fun tune(inputId: String, channelId: Long, name: String) {
        History.record(this, "antenna:$channelId", "antenna", name.ifBlank { "Antenna channel" }, "Antenna", null,
            org.json.JSONObject().put("id", channelId).put("input", inputId).put("name", name))
        runCatching { tv.tune(inputId, TvContract.buildChannelUri(channelId)) }.onFailure { fallBack() }
        if (name.isNotEmpty()) showBanner(name)
    }

    private var fellBack = false
    private fun fallBack() {
        if (fellBack) return
        fellBack = true
        val id = intent.getLongExtra(EXTRA_CHANNEL_ID, -1)
        val opened = runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, TvContract.buildChannelUri(id)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!opened) Toast.makeText(this, "This channel couldn't be played.", Toast.LENGTH_LONG).show()
        finish()
    }

    private fun showInfo(c: TvChannel) {
        val now = System.currentTimeMillis()
        val list = programs[c.id].orEmpty()
        val current = list.firstOrNull { it.start <= now && it.end > now }
        val next = list.firstOrNull { it.start >= (current?.end ?: now) }
        val fmt = DateFormat.getTimeInstance(DateFormat.SHORT)
        val text = buildString {
            append("${c.number}  ${c.name}")
            current?.let { append("\nNow: ${it.title}  (until ${fmt.format(Date(it.end))})") }
            current?.description?.let { append("\n$it") }
            next?.let { append("\nNext: ${it.title} at ${fmt.format(Date(it.start))}") }
        }
        showBanner(text)
    }

    private fun showBanner(text: String) {
        banner.text = text
        banner.visibility = android.view.View.VISIBLE
        handler.removeCallbacks(hideBanner)
        handler.postDelayed(hideBanner, 5_000)
    }

    private fun step(delta: Int) {
        if (channels.isEmpty()) return
        index = (index + delta + channels.size) % channels.size
        val c = channels[index]
        runCatching { tv.tune(c.inputId, TvContract.buildChannelUri(c.id)) }
        intent.putExtra(EXTRA_CHANNEL_ID, c.id)
        showInfo(c)
    }

    private var passthrough = false

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Passthrough: everything but Back and Home goes to the tuner (number entry, channel up/down).
        if (passthrough && event.keyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_HOME) {
            val keyName = KeyEvent.keyCodeToString(event.keyCode).removePrefix("KEYCODE_")
            if (event.action == KeyEvent.ACTION_DOWN) keys = (keys + " " + keyName).takeLast(60)
            val taken = tv.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_DOWN) status = (status.substringBefore(";")) + "; last key $keyName " + if (taken) "taken by the tuner" else "ignored by the tuner"
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { step(1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { step(-1); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO -> {
                channels.getOrNull(index)?.let { showInfo(it) }; return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        runCatching { tv.reset() }
        if (!isFinishing) finish()
    }

    companion object {
        const val EXTRA_CHANNEL_ID = "channel_id"
        const val EXTRA_INPUT_ID = "input_id"
        const val EXTRA_NAME = "name"
        const val EXTRA_PASSTHROUGH = "passthrough"

        /** What the tuner in Shift TV's own player did, for Advanced → Testing. */
        @Volatile var status = ""
        @Volatile var keys = ""

        /** The antenna tuner in Shift TV's own player. */
        fun startTuner(context: Context, inputId: String) {
            status = ""; keys = ""
            context.startActivity(Intent(context, LiveTvActivity::class.java).putExtra(EXTRA_PASSTHROUGH, inputId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        fun start(context: Context, channel: TvChannel) {
            context.startActivity(
                Intent(context, LiveTvActivity::class.java)
                    .putExtra(EXTRA_CHANNEL_ID, channel.id)
                    .putExtra(EXTRA_INPUT_ID, channel.inputId)
                    .putExtra(EXTRA_NAME, "${channel.number}  ${channel.name}")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
