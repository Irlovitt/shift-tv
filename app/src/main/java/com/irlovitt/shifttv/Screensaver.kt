package com.irlovitt.shifttv

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import androidx.compose.ui.graphics.asAndroidBitmap
import java.io.File
import org.json.JSONObject

/**
 * Shift's screensaver, replacing Fire TV's: artwork from your Plex server or movie library,
 * a clock and what's playing. Everything drifts slowly so nothing burns into the screen.
 */
object Screensaver {
    private const val AMAZON_DEFAULT = "com.amazon.bueller.photos/.daydream.ScreenSaverService"
    private fun prefs(c: Context) = c.getSharedPreferences("shifttv_screensaver", Context.MODE_PRIVATE)

    fun component(c: Context) = ComponentName(c, ShiftDream::class.java).flattenToShortString()

    /** "shift", "firetv" or "off", from the TV's own settings. */
    fun current(c: Context): String {
        val enabled = android.provider.Settings.Secure.getInt(c.contentResolver, "screensaver_enabled", 1) == 1
        val comp = android.provider.Settings.Secure.getString(c.contentResolver, "screensaver_components").orEmpty()
        return when {
            !enabled -> "off"
            comp.contains(c.packageName) -> "shift"
            else -> "firetv"
        }
    }

    /** Switches the TV's screensaver through one-press setup. Call off the main thread. */
    fun set(c: Context, which: String): Boolean {
        if (current(c) == "firetv") android.provider.Settings.Secure.getString(c.contentResolver, "screensaver_components")
            ?.takeIf { it.isNotBlank() }?.let { prefs(c).edit().putString("previous", it).apply() }
        val cmds = when (which) {
            "shift" -> arrayOf("settings put secure screensaver_components ${component(c)}", "settings put secure screensaver_enabled 1",
                "settings put secure screensaver_activate_on_sleep 0", "settings put secure screensaver_activate_on_dock 0")
            "firetv" -> arrayOf("settings put secure screensaver_components ${prefs(c).getString("previous", null) ?: AMAZON_DEFAULT}", "settings put secure screensaver_enabled 1")
            else -> arrayOf("settings put secure screensaver_enabled 0")
        }
        SelfSetup.shell(c, *cmds) ?: return false
        Thread.sleep(300)
        return current(c) == which
    }

    /** Shows the screensaver now, as a preview. Call off the main thread. */
    fun preview(c: Context) {
        SelfSetup.shell(c, "cmd dreams start-dreaming ${component(c)} ${component(c)}", "am start -n com.android.systemui/.Somnambulator")
    }

    /** Pictures to show: Plex artwork if connected, else posters Shift has looked up for your movies. Call off the main thread. */
    fun pictures(c: Context): List<String> {
        val out = mutableListOf<String>()
        Servers.connected(c).forEach { srv ->
            runCatching {
                srv.sections(c).filter { it.type == "movie" || it.type == "show" }.forEach { s ->
                    srv.recentlyAdded(c, s.key).forEach { item -> srv.image(c, item.art ?: item.thumb, 1280, 720)?.let(out::add) }
                }
            }
        }
        if (out.isEmpty()) File(c.filesDir, "meta").listFiles()?.forEach { f ->
            runCatching { JSONObject(f.readText()).optJSONObject("originalimage")?.optString("source")?.takeIf { it.isNotBlank() }?.let(out::add) }
        }
        return out.shuffled()
    }
}

class ShiftDream : DreamService() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var image: ImageView
    private lateinit var info: LinearLayout
    private lateinit var playing: TextView
    private var pictures: List<String> = emptyList()
    private var index = 0
    private var corner = 0

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = false
        fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        root.addView(image, FrameLayout.LayoutParams(-1, -1))
        // Darken the bottom so the clock stays readable over bright artwork.
        root.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0x00000000))
        }, FrameLayout.LayoutParams(-1, dp(260), Gravity.BOTTOM))
        info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextClock(this@ShiftDream).apply { setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 64f); format12Hour = "h:mm"; format24Hour = "H:mm" })
            addView(TextClock(this@ShiftDream).apply { setTextColor(0xCCFFFFFF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); format12Hour = "EEEE, MMMM d"; format24Hour = "EEEE, d MMMM" })
            playing = TextView(this@ShiftDream).apply { setTextColor(0xFF8FB4FF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f) }
            addView(playing)
        }
        root.addView(info, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(64), 0, dp(64), dp(48)) })
        setContentView(root)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        Thread {
            pictures = runCatching { Screensaver.pictures(applicationContext) }.getOrDefault(emptyList())
            handler.post { next() }
        }.start()
    }

    private fun next() {
        playing.text = if (NowPlaying.isPlaying) "\u266B  " + listOfNotNull(NowPlaying.title, NowPlaying.subtitle).filter { it.isNotBlank() }.joinToString(" \u00b7 ") else ""
        // Move the clock between corners now and then to protect the screen.
        corner = (corner + 1) % 4
        (info.layoutParams as FrameLayout.LayoutParams).gravity = (if (corner < 2) Gravity.BOTTOM else Gravity.TOP) or (if (corner % 2 == 0) Gravity.START else Gravity.END)
        info.requestLayout()
        val url = pictures.getOrNull(index++ % pictures.size.coerceAtLeast(1))
        if (url != null) Thread {
            val bmp: Bitmap? = runCatching { FreeTv.logo(applicationContext, url, max = 1280)?.asAndroidBitmap() }.getOrNull()
            handler.post {
                image.animate().alpha(0f).setDuration(800).withEndAction {
                    if (bmp != null) image.setImageBitmap(bmp)
                    image.scaleX = 1.0f; image.scaleY = 1.0f
                    image.animate().alpha(if (bmp != null) 1f else 0f).setDuration(1200).start()
                    // Slow zoom while each picture shows.
                    image.animate().scaleX(1.08f).scaleY(1.08f).setStartDelay(1200).setDuration(18_000).start()
                }.start()
            }
        }.start()
        handler.postDelayed({ next() }, 20_000)
    }

    override fun onDreamingStopped() {
        handler.removeCallbacksAndMessages(null)
        super.onDreamingStopped()
    }
}
