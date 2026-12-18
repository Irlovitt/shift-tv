package com.irlovitt.shifttv

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Short clicks for moving around, selecting and going back.
 *
 * The sounds are generated on the TV the first time (tiny decaying tones), so there are no
 * audio files to license or ship.
 */
class NavSounds(context: Context) {
    private val pool = SoundPool.Builder()
        .setMaxStreams(3)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()

    private val move = load(context, "nav_move.wav", freq = 1_800.0, millis = 14, decay = 260.0)
    private val select = load(context, "nav_select.wav", freq = 1_100.0, millis = 28, decay = 140.0)
    private val back = load(context, "nav_back.wav", freq = 700.0, millis = 26, decay = 150.0)

    fun playMove() = play(move, 0.35f)
    fun playSelect() = play(select, 0.45f)
    fun playBack() = play(back, 0.45f)

    fun release() = pool.release()

    private fun play(id: Int, volume: Float) {
        if (id != 0) pool.play(id, volume, volume, 1, 0, 1f)
    }

    private fun load(context: Context, name: String, freq: Double, millis: Int, decay: Double): Int = runCatching {
        val file = File(context.cacheDir, name)
        if (!file.exists()) writeTone(file, freq, millis, decay)
        pool.load(file.path, 1)
    }.getOrDefault(0)

    /** Writes a mono 16-bit WAV of a sine tone with a fast exponential fade. */
    private fun writeTone(file: File, freq: Double, millis: Int, decay: Double) {
        val rate = 44_100
        val samples = rate * millis / 1000
        val pcm = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            val t = i.toDouble() / rate
            val value = sin(2 * PI * freq * t) * exp(-decay * t) * 0.8
            pcm.putShort((value * Short.MAX_VALUE).toInt().toShort())
        }
        val data = pcm.array()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data.size); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(data.size)
        }
        FileOutputStream(file).use { it.write(header.array()); it.write(data) }
    }
}
