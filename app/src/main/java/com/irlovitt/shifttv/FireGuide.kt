package com.irlovitt.shifttv

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Antenna channels from Fire TV's own guide. Fire OS keeps its channel database from every app,
 * but its guide is on screen, and one-press setup's ADB link can read a screen's text the way a
 * screen reader does (uiautomator). So Shift TV opens Fire TV's guide, reads it page by page, and
 * keeps the antenna channels (numbers like 9.3) with what's on. To play one, it moves Fire TV's
 * guide to that channel and presses OK, as you would.
 *
 * Fire TV's guide is on screen while this runs (under a minute for an import, a few seconds to
 * change channel). If Amazon changes its guide's layout, this needs updating.
 */
object FireGuide {
    data class Node(val text: String, val x1: Int, val y1: Int, val x2: Int, val y2: Int, val focused: Boolean, val selected: Boolean = false) {
        val cy get() = (y1 + y2) / 2
    }

    /** Steps of the last channel change, for Advanced → Testing. */
    val log = java.util.concurrent.CopyOnWriteArrayList<String>()
    private fun note(s: String) { log += s; while (log.size > 25) log.removeAt(0) }

    /** What the import or channel change is doing, for the screen that started it. */
    @Volatile var status: String = ""
    @Volatile var busy = false

    private val NUMBER = Regex("^\\d{1,3}\\.\\d{1,2}$")
    private val TIME = Regex("^(\\d{1,2}):(\\d{2}) ?([AP]M)$", RegexOption.IGNORE_CASE)

    private fun file(c: Context) = File(c.filesDir, "fire_guide.json")

    // ------------------------------------------------------------------ reading the screen

    /** The app on screen at the last read. */
    @Volatile private var onScreen = ""

    /** True while Fire TV's Live TV is in front; false once someone leaves it (Back, Home). */
    private fun inLiveTv() = onScreen == LIVE_TV

    private const val LIVE_TV = "com.amazon.tv.livetv"

    private fun dump(c: Context): List<Node> {
        val xml = SelfSetup.shell(c, "uiautomator dump /data/local/tmp/shifttv-ui.xml >/dev/null 2>&1; cat /data/local/tmp/shifttv-ui.xml")?.firstOrNull().orEmpty()
        onScreen = Regex(" package=\"([^\"]+)\"").find(xml)?.groupValues?.get(1).orEmpty()
        return Regex("<node [^>]*>").findAll(xml).mapNotNull { m ->
            val tag = m.value
            fun attr(n: String) = Regex(" $n=\"([^\"]*)\"").find(tag)?.groupValues?.get(1).orEmpty()
            val text = attr("text").ifBlank { attr("content-desc") }.let(::unescape).trim()
            val b = Regex("\\[(\\d+),(\\d+)]\\[(\\d+),(\\d+)]").find(attr("bounds"))?.groupValues ?: return@mapNotNull null
            Node(text, b[1].toInt(), b[2].toInt(), b[3].toInt(), b[4].toInt(), attr("focused") == "true", attr("selected") == "true")
        }.toList()
    }

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")

    private fun key(c: Context, vararg keys: String) = SelfSetup.shell(c, "input keyevent ${keys.joinToString(" ")}")

    data class Row(val number: String, val name: String, val programs: List<TvProgramText>)
    data class TvProgramText(val title: String, val start: Long, val end: Long)

    /** Channel rows on screen: number, name, and shows placed in time by the guide's time labels. */
    private fun rows(nodes: List<Node>): List<Row> {
        val numbers = nodes.filter { NUMBER.matches(it.text) }.sortedBy { it.cy }
        if (numbers.isEmpty()) return emptyList()
        val toTime = timeScale(nodes, numbers.first().y1)
        return numbers.mapIndexed { i, n ->
            val top = if (i == 0) n.y1 - (n.y2 - n.y1) else (numbers[i - 1].cy + n.cy) / 2
            val bottom = if (i == numbers.lastIndex) n.y2 + (n.y2 - n.y1) else (n.cy + numbers[i + 1].cy) / 2
            val inRow = nodes.filter { it !== n && it.text.isNotEmpty() && it.cy in top..bottom && it.x1 >= n.x1 && !NUMBER.matches(it.text) }
                .sortedBy { it.x1 }
            // The name sits beside the number; shows are to the right of the name column.
            val name = inRow.firstOrNull { it.x1 < n.x2 + 400 && !TIME.matches(it.text) }
            val shows = inRow.filter { it !== name && (name == null || it.x1 >= name.x2) && !TIME.matches(it.text) }
            Row(n.text, name?.text.orEmpty(), shows.mapNotNull { s ->
                val start = toTime?.invoke(s.x1) ?: return@mapNotNull null
                val end = toTime(s.x2)
                TvProgramText(s.text, round5(start), round5(end))
            })
        }
    }

    /** Maps a screen x to a time, from the row of time labels (1:00 AM, 1:30 AM…) above the channels. */
    private fun timeScale(nodes: List<Node>, firstRowTop: Int): ((Int) -> Long)? {
        val labels = nodes.filter { TIME.matches(it.text) && it.y2 <= firstRowTop }
        val row = labels.groupBy { it.cy / 10 }.maxByOrNull { it.value.size }?.value?.sortedBy { it.x1 } ?: return null
        if (row.size < 2) return null
        val times = mutableListOf<Long>()
        row.forEach { label ->
            var t = clock(label.text)
            if (times.isNotEmpty() && t < times.last()) t += 86_400_000L
            times += t
        }
        val perPx = (times.last() - times.first()).toDouble() / (row.last().x1 - row.first().x1).coerceAtLeast(1)
        return { x -> times.first() + ((x - row.first().x1) * perPx).toLong() }
    }

    /** A clock label as a time today (or tomorrow, just after midnight). */
    private fun clock(text: String): Long {
        val m = TIME.find(text)!!.groupValues
        val cal = Calendar.getInstance()
        var h = m[1].toInt() % 12
        if (m[3].equals("PM", true)) h += 12
        val nowH = cal.get(Calendar.HOUR_OF_DAY)
        cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, m[2].toInt()); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        // The guide starts at the current half hour; a label far behind now belongs to tomorrow.
        if (h < nowH - 2) cal.add(Calendar.DAY_OF_MONTH, 1)
        return cal.timeInMillis
    }

    private fun round5(t: Long) = (t + 150_000) / 300_000 * 300_000

    // ------------------------------------------------------------------ opening the guide

    private fun openGuide(c: Context): Boolean {
        HomeTakeover.visiting(c)
        val opened = runCatching {
            c.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse("content://android.media.tv/channel/2147483647"), "vnd.android.cursor.item/channel")
                .setPackage("com.amazon.tv.livetv").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!opened) return false
        SystemClock.sleep(5_000)
        key(c, "KEYCODE_GUIDE")
        SystemClock.sleep(3_500)
        // Pick the guide's "Antenna Channels" filter, if a tap reaches it.
        dump(c).firstOrNull { it.text.equals("Antenna Channels", true) }?.let { f ->
            SelfSetup.shell(c, "input tap ${(f.x1 + f.x2) / 2} ${(f.y1 + f.y2) / 2}")
            SystemClock.sleep(2_500)
        }
        return true
    }

    private fun backToShift(c: Context) {
        key(c, "KEYCODE_BACK"); SystemClock.sleep(600); key(c, "KEYCODE_BACK")
        SystemClock.sleep(600)
        runCatching { c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
    }

    private fun order(n: String) = n.split('.').let { it[0].toInt() * 1000 + (it.getOrNull(1)?.toIntOrNull() ?: 0) }

    // ------------------------------------------------------------------ import

    /** Reads every antenna channel from Fire TV's guide and saves them. Blocks: call off the main thread. */
    fun import(c: Context, onDone: (Int) -> Unit = {}) {
        if (busy) return
        busy = true
        try {
            if (!SelfSetup.isSetUp(c)) { status = "Needs one-press setup first."; onDone(0); return }
            status = "Opening Fire TV's guide\u2026"
            if (!openGuide(c)) { status = "Fire TV's Live TV didn't open."; onDone(0); return }
            val found = linkedMapOf<String, Row>()
            var stopped = false
            // Read, move down a page, read again, until nothing new; then the same going up.
            for (dir in listOf("KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_UP")) {
                if (stopped) break
                var stale = 0
                repeat(60) {
                    if (stale >= 2) return@repeat
                    val before = found.size
                    val nodes = dump(c)
                    // Someone left Fire TV's guide: stop pressing keys at once.
                    if (nodes.isEmpty() || !inLiveTv()) { stale = 99; stopped = true; return@repeat }
                    rows(nodes).forEach { r ->
                        found.merge(r.number, r) { old, new ->
                            // Combine every read of this row; a show seen twice keeps one copy.
                            val all = (old.programs + new.programs).sortedBy { it.start }
                            val merged = mutableListOf<TvProgramText>()
                            all.forEach { p -> if (merged.none { it.title == p.title && kotlin.math.abs(it.start - p.start) < 20 * 60_000 }) merged += p }
                            Row(old.number, old.name.ifBlank { new.name }, merged)
                        }
                    }
                    status = "Reading Fire TV's guide\u2026 ${found.size} antenna channels so far"
                    stale = if (found.size == before) stale + 1 else 0
                    key(c, *Array(5) { dir })
                    SystemClock.sleep(1_200)
                }
            }
            if (stopped) {
                status = "The import stopped because Fire TV's guide was closed. Choose Update Fire TV channels again and don't press anything until Shift TV comes back."
                if (found.size < 3) { onDone(0); return }
            } else backToShift(c)
            if (found.isEmpty()) {
                status = "No antenna channels found in Fire TV's guide. Is ADB debugging on, and does Fire TV's Live TV show channels?"
                onDone(0); return
            }
            save(c, found.values.sortedBy { order(it.number) })
            status = "Imported ${found.size} antenna channels from Fire TV's guide."
            onDone(found.size)
        } finally {
            busy = false
        }
    }

    private fun save(c: Context, rows: List<Row>) {
        val arr = JSONArray()
        rows.forEach { r ->
            arr.put(JSONObject().put("number", r.number).put("name", r.name).put("programs", JSONArray().apply {
                r.programs.forEach { p -> put(JSONObject().put("title", p.title).put("start", p.start).put("end", p.end)) }
            }))
        }
        file(c).writeText(JSONObject().put("at", System.currentTimeMillis()).put("channels", arr).toString())
    }

    /** When the channels were last read, or 0. */
    fun importedAt(c: Context): Long = runCatching { JSONObject(file(c).readText()).optLong("at") }.getOrDefault(0L)

    private fun load(c: Context): List<Row> = runCatching {
        val arr = JSONObject(file(c).readText()).getJSONArray("channels")
        (0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
            val ps = o.optJSONArray("programs") ?: JSONArray()
            Row(o.getString("number"), o.optString("name"), (0 until ps.length()).map { ps.getJSONObject(it) }.map {
                TvProgramText(it.getString("title"), it.getLong("start"), it.getLong("end"))
            })
        }
    }.getOrDefault(emptyList())

    private fun id(number: String) = -(0x100000000L + (("fireguide/$number").hashCode().toLong() and 0x7fffffffL)) - 1

    /** The imported antenna channels, as guide channels. */
    fun channels(c: Context): List<TvChannel> = load(c).map { r ->
        TvChannel(id = id(r.number), inputId = "", number = r.number, name = r.name.ifBlank { r.number },
            packageName = null, appLink = null, source = LiveTv.FIRE_TV, stream = null)
    }

    fun programs(c: Context): Map<Long, List<TvProgram>> = load(c).associate { r ->
        id(r.number) to r.programs.map { TvProgram(id(r.number), it.title, it.start, it.end, null) }
    }

    fun isImported(channel: TvChannel) = channel.id == id(channel.number) && channel.inputId.isEmpty() && channel.source == LiveTv.FIRE_TV

    // ------------------------------------------------------------------ play

    /** Plays an imported channel: Fire TV's guide is moved to it and OK pressed. */
    fun play(c: Context, number: String) {
        if (busy) return
        Thread {
            busy = true
            try {
                status = "Changing to $number\u2026"
                if (!openGuide(c)) { status = "Fire TV's Live TV didn't open."; return@Thread }
                val target = order(number)
                log.clear(); note("Change to $number")
                repeat(60) { step ->
                    val nodes = dump(c)
                    if (!inLiveTv()) { note("Fire TV's guide isn't on screen (showing $onScreen); stopped"); status = "Stopped: Fire TV's guide was closed."; return@Thread }
                    val numbers = nodes.filter { NUMBER.matches(it.text) }
                    // The highlighted spot: focused, else selected; the biggest such box.
                    val focus = (nodes.filter { it.focused }.ifEmpty { nodes.filter { it.selected } })
                        .filter { it.y2 - it.y1 < 400 }.maxByOrNull { (it.x2 - it.x1) * (it.y2 - it.y1) }
                    if (step < 3) note("read ${nodes.size} items, numbers ${numbers.joinToString(",") { it.text }.take(80)}; highlight ${focus?.let { "'${it.text.take(30)}' at y${it.y1}-${it.y2}" } ?: "none found"}")
                    if (focus == null || numbers.isEmpty()) { SystemClock.sleep(1_000); return@repeat }
                    val here = numbers.minByOrNull { kotlin.math.abs(it.cy - focus.cy) }!!
                    val diff = target - order(here.text)
                    note("on ${here.text}" + when { diff == 0 -> ", pressing OK"; diff > 0 -> ", down"; else -> ", up" })
                    when {
                        diff == 0 -> { key(c, "KEYCODE_DPAD_CENTER"); status = "Playing $number."; return@Thread }
                        diff > 0 -> key(c, "KEYCODE_DPAD_DOWN")
                        else -> key(c, "KEYCODE_DPAD_UP")
                    }
                    SystemClock.sleep(350)
                }
                note("gave up after 60 tries")
                status = "Couldn't find $number in Fire TV's guide."
            } finally {
                busy = false
            }
        }.start()
    }
}
