package com.irlovitt.shifttv

import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

data class SpeedResult(
    val downloadMbps: Double,
    val latencyMs: Int,
    val jitterMs: Int,
) {
    /** What the connection can comfortably stream, using common bitrate needs. */
    val streamingVerdict: String
        get() = when {
            downloadMbps >= 40 -> "Good for 4K HDR"
            downloadMbps >= 25 -> "Good for 4K"
            downloadMbps >= 8 -> "Good for HD; 4K may buffer"
            else -> "May buffer even in HD"
        }
}

/** A simple speed test against Cloudflare's public speed test endpoints. Call off the main thread. */
object SpeedTest {
    private const val BASE = "https://speed.cloudflare.com/__down?bytes="

    fun run(onProgress: (String) -> Unit): SpeedResult {
        onProgress("Measuring latency…")
        val pings = (1..6).mapNotNull { timeRequestMs("${BASE}0") }.drop(1)
        val latency = if (pings.isEmpty()) 0 else pings.sorted()[pings.size / 2]
        val jitter = if (pings.size < 2) 0 else pings.zipWithNext { a, b -> abs(a - b) }.average().toInt()

        onProgress("Measuring download speed…")
        val mbps = downloadMbps(maxBytes = 50_000_000L, maxMillis = 10_000L)
        return SpeedResult(downloadMbps = mbps, latencyMs = latency, jitterMs = jitter)
    }

    private fun timeRequestMs(url: String): Int? = runCatching {
        val start = System.nanoTime()
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            useCaches = false
        }
        conn.inputStream.use { it.readBytes() }
        conn.disconnect()
        ((System.nanoTime() - start) / 1_000_000).toInt()
    }.getOrNull()

    private fun downloadMbps(maxBytes: Long, maxMillis: Long): Double = runCatching {
        val conn = (URL(BASE + maxBytes).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 10_000
            useCaches = false
        }
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        val start = System.nanoTime()
        conn.inputStream.use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if ((System.nanoTime() - start) / 1_000_000 > maxMillis) break
            }
        }
        conn.disconnect()
        val seconds = ((System.nanoTime() - start) / 1e9).coerceAtLeast(0.1)
        total * 8 / 1e6 / seconds
    }.getOrDefault(0.0)
}
