package com.irlovitt.shifttv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/**
 * SiliconDust HDHomeRun network tuners: found on the home network, scanned with the tuner's own
 * channel scan, and played in Shift TV's player. Everything stays on the home network except the
 * guide listings, which come from SiliconDust's free guide service (the same one their app uses).
 */
object HdHomeRun {
    const val SOURCE = "HDHomeRun"

    data class Device(
        val id: String,
        val name: String,
        val base: String,
        val tuners: Int,
        val auth: String?,
    )

    data class Status(val scanning: Boolean, val progress: Int, val found: Int, val sources: List<String>)

    private fun prefs(c: Context) = c.getSharedPreferences("shifttv", Context.MODE_PRIVATE)

    fun enabled(c: Context) = prefs(c).getBoolean("livetv_hdhr", true)
    fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean("livetv_hdhr", on).apply()

    /** Addresses typed in by hand, for networks where discovery doesn't reach the tuner. */
    fun manual(c: Context): Set<String> = prefs(c).getStringSet("hdhr_manual", emptySet()) ?: emptySet()
    fun addManual(c: Context, address: String) {
        val a = address.trim().removeSuffix("/").let { if (it.startsWith("http")) it else "http://$it" }
        prefs(c).edit().putStringSet("hdhr_manual", manual(c) + a).apply()
    }

    @Volatile private var cached: Pair<Long, List<Device>>? = null

    /** Tuners on the home network (cached for a few minutes). Call off the main thread. */
    fun devices(c: Context, fresh: Boolean = false): List<Device> {
        cached?.let { (t, list) -> if (!fresh && System.currentTimeMillis() - t < 5 * 60_000) return list }
        val bases = (broadcastDiscover() + manual(c) + (prefs(c).getStringSet("hdhr_seen", emptySet()) ?: emptySet())).distinct()
        val found = bases.mapNotNull { base -> runCatching { describe(base) }.getOrNull() }.distinctBy { it.id }
        if (found.isNotEmpty()) prefs(c).edit().putStringSet("hdhr_seen", found.map { it.base }.toSet()).apply()
        cached = System.currentTimeMillis() to found
        return found
    }

    private fun describe(base: String): Device {
        val j = JSONObject(get("$base/discover.json", 3_000))
        return Device(
            id = j.getString("DeviceID"),
            name = j.optString("FriendlyName", "HDHomeRun").ifBlank { "HDHomeRun" } + j.optString("ModelNumber").let { if (it.isBlank()) "" else " ($it)" },
            base = j.optString("BaseURL", base).ifBlank { base }.removeSuffix("/"),
            tuners = j.optInt("TunerCount", 0),
            auth = j.optString("DeviceAuth").ifBlank { null },
        )
    }

    /** SiliconDust's discovery: a broadcast on UDP 65001 that every HDHomeRun answers. */
    private fun broadcastDiscover(): List<String> = runCatching {
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = 400
            val request = packet(2, tlv(0x01, 0xFFFFFFFF.toInt()) + tlv(0x02, 0xFFFFFFFF.toInt()))
            socket.send(DatagramPacket(request, request.size, InetAddress.getByName("255.255.255.255"), 65001))
            val out = mutableListOf<String>()
            val buf = ByteArray(2048)
            val until = System.currentTimeMillis() + 1_200
            while (System.currentTimeMillis() < until) {
                val p = DatagramPacket(buf, buf.size)
                if (runCatching { socket.receive(p) }.isFailure) continue
                out += parseReply(buf.copyOf(p.length)) ?: "http://${p.address.hostAddress}"
            }
            out
        }
    }.getOrDefault(emptyList())

    private fun tlv(tag: Int, value: Int) = byteArrayOf(tag.toByte(), 4) +
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(value).array()

    private fun packet(type: Int, payload: ByteArray): ByteArray {
        val head = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putShort(type.toShort()).putShort(payload.size.toShort()).array()
        val body = head + payload
        val crc = CRC32().apply { update(body) }.value
        return body + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(crc.toInt()).array()
    }

    /** The base URL tag (0x2A) from a discovery reply, if the tuner sent one. */
    private fun parseReply(b: ByteArray): String? {
        if (b.size < 8 || ((b[0].toInt() and 0xff) shl 8 or (b[1].toInt() and 0xff)) != 3) return null
        var i = 4
        val end = b.size - 4
        while (i < end) {
            val tag = b[i].toInt() and 0xff
            var len = b[i + 1].toInt() and 0xff
            i += 2
            if (len and 0x80 != 0) { len = (len and 0x7f) or ((b[i].toInt() and 0xff) shl 7); i++ }
            if (i + len > end) return null
            if (tag == 0x2A) return String(b, i, len).trim().removeSuffix("/")
            i += len
        }
        return null
    }

    /** Channels the tuners found in their last scan. Call off the main thread. */
    fun channels(c: Context): List<TvChannel> = devices(c).flatMap { d ->
        runCatching {
            val arr = JSONArray(get("${d.base}/lineup.json", 5_000))
            (0 until arr.length()).map { arr.getJSONObject(it) }
                .filter { it.optInt("DRM", 0) == 0 && it.optString("URL").isNotBlank() }
                .map { ch ->
                    val number = ch.optString("GuideNumber")
                    TvChannel(
                        id = channelId(d.id, number), inputId = "", number = number,
                        name = ch.optString("GuideName").ifBlank { number }, packageName = null, appLink = null,
                        source = SOURCE, stream = ch.getString("URL"),
                    )
                }
        }.getOrDefault(emptyList())
    }

    /** Below every other source's ids (Fire TV's are positive, free channels' are 31-bit negatives). */
    private fun channelId(device: String, number: String) =
        -(0x80000000L + ((device + "/" + number).hashCode().toLong() and 0x7fffffffL)) - 1

    /** Listings for the next few hours from SiliconDust's free guide. Call off the main thread. */
    fun programs(c: Context): Map<Long, List<TvProgram>> {
        val out = mutableMapOf<Long, List<TvProgram>>()
        devices(c).forEach { d ->
            val auth = d.auth ?: return@forEach
            runCatching {
                val arr = JSONArray(get("https://api.hdhomerun.com/api/guide.php?DeviceAuth=${java.net.URLEncoder.encode(auth, "UTF-8")}", 10_000))
                for (i in 0 until arr.length()) {
                    val ch = arr.getJSONObject(i)
                    val id = channelId(d.id, ch.optString("GuideNumber"))
                    val guide = ch.optJSONArray("Guide") ?: continue
                    out[id] = (0 until guide.length()).map { guide.getJSONObject(it) }.map { p ->
                        val ep = p.optString("EpisodeTitle").ifBlank { null }
                        TvProgram(id, p.optString("Title") + (ep?.let { ": $it" } ?: ""), p.optLong("StartTime") * 1000, p.optLong("EndTime") * 1000, p.optString("Synopsis").ifBlank { null })
                    }
                }
            }
        }
        return out
    }

    /** The tuner's scan state. Call off the main thread. */
    fun status(d: Device): Status? = runCatching {
        val j = JSONObject(get("${d.base}/lineup_status.json", 3_000))
        val list = j.optJSONArray("SourceList")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: listOf("Antenna")
        Status(j.optInt("ScanInProgress") == 1, j.optInt("Progress"), j.optInt("Found"), list)
    }.getOrNull()

    /** Starts the tuner's own channel scan ("Antenna" or "Cable"). Call off the main thread. */
    fun startScan(d: Device, source: String): Boolean = runCatching {
        val conn = URL("${d.base}/lineup.post?scan=start&source=${java.net.URLEncoder.encode(source, "UTF-8")}").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"; conn.connectTimeout = 3_000; conn.readTimeout = 5_000
        conn.doOutput = true; conn.outputStream.close()
        val ok = conn.responseCode in 200..299
        conn.disconnect()
        cached = null
        ok
    }.getOrDefault(false)

    private fun get(url: String, timeout: Int): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeout; readTimeout = timeout * 2
            setRequestProperty("User-Agent", "Shift-TV")
        }
        try {
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
            return conn.inputStream.use { it.readBytes().decodeToString() }
        } finally { conn.disconnect() }
    }

    /** A tuner stream: plain MPEG-TS, which has no file extension to say so. */
    fun isStream(url: String) = Regex(":5004/(auto|tuner\\d+)/").containsMatchIn(url)
}
