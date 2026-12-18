package com.irlovitt.shifttv.desktop

import java.io.File
import java.util.concurrent.TimeUnit

/** An installed Linux app, read from its .desktop file. [shift] marks apps made for Shift TV (X-ShiftTV-App=true). */
data class LinuxApp(val id: String, val name: String, val exec: String, val icon: String?, val shift: Boolean, val art: String?, val categories: List<String>)

/** Finding and starting apps, playing media with mpv, and the PC's power, sound and network. */
object Linux {
    private val home = System.getProperty("user.home")

    private val appDirs = listOf(
        "/usr/share/applications", "/usr/local/share/applications",
        "/var/lib/flatpak/exports/share/applications", "$home/.local/share/flatpak/exports/share/applications",
        "$home/.local/share/applications", "/var/lib/snapd/desktop/applications",
    )

    /** Every app with a menu entry, Shift apps first. */
    fun apps(): List<LinuxApp> = appDirs.map(::File).filter { it.isDirectory }.flatMap { d -> d.listFiles { f -> f.name.endsWith(".desktop") }.orEmpty().toList() }
        .mapNotNull(::parse).distinctBy { it.id }.filterNot { it.id == "shifttv" }
        .sortedWith(compareBy({ !it.shift }, { it.name.lowercase() }))

    private fun parse(f: File): LinuxApp? = runCatching {
        val entry = mutableMapOf<String, String>()
        var inMain = false
        f.forEachLine { line ->
            val l = line.trim()
            if (l.startsWith("[")) inMain = l == "[Desktop Entry]"
            else if (inMain && '=' in l) entry.putIfAbsent(l.substringBefore('=').trim(), l.substringAfter('=').trim())
        }
        if (entry["Type"] != "Application" || entry["NoDisplay"] == "true" || entry["Hidden"] == "true") return null
        val exec = entry["Exec"] ?: return null
        LinuxApp(
            id = f.name.removeSuffix(".desktop"),
            name = entry["Name"] ?: return null,
            exec = exec,
            icon = entry["Icon"],
            shift = entry["X-ShiftTV-App"] == "true",
            art = entry["X-ShiftTV-Art"],
            categories = entry["Categories"].orEmpty().split(';').filter { it.isNotBlank() },
        )
    }.getOrNull()

    /** Starts an app; Shift's window comes back when it closes. */
    fun launch(app: LinuxApp): Process? {
        val cmd = app.exec.replace(Regex("%[fFuUdDnNickvm]"), "").trim()
        return runCatching { ProcessBuilder("sh", "-c", cmd).inheritIO().start() }.getOrNull()
    }

    fun has(cmd: String) = runCatching { ProcessBuilder("sh", "-c", "command -v $cmd").start().waitFor() == 0 }.getOrDefault(false)

    /** Plays a file full screen with mpv, resuming where it was left off. */
    fun play(path: String): Process? = runCatching {
        ProcessBuilder("mpv", "--fs", "--save-position-on-quit", "--hwdec=auto-safe", "--osd-level=1", path).inheritIO().start()
    }.getOrNull()

    val videoExt = setOf("mkv", "mp4", "avi", "mov", "m4v", "webm", "ts", "wmv")
    val audioExt = setOf("mp3", "flac", "ogg", "opus", "m4a", "aac", "wav")

    /** Media in the home folder and on plugged-in drives. */
    fun media(kind: String, ext: Set<String>): List<File> {
        val roots = listOf(File(home, kind)) + listOf("/media/${System.getProperty("user.name")}", "/run/media/${System.getProperty("user.name")}", "/mnt")
            .map(::File).flatMap { it.listFiles()?.toList().orEmpty() }
        val out = mutableListOf<File>()
        fun walk(d: File, depth: Int) {
            if (depth > 6 || out.size > 5000) return
            d.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { f ->
                if (f.name.startsWith(".")) return@forEach
                if (f.isDirectory) walk(f, depth + 1) else if (f.extension.lowercase() in ext) out += f
            }
        }
        roots.filter { it.isDirectory }.forEach { walk(it, 0) }
        return out.distinctBy { it.absolutePath }
    }

    private fun run(vararg cmd: String): String? = runCatching {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        p.waitFor(5, TimeUnit.SECONDS); p.inputStream.bufferedReader().readText().trim()
    }.getOrNull()

    fun volume(step: String) { run("wpctl", "set-volume", "-l", "1.0", "@DEFAULT_AUDIO_SINK@", step) ?: run("amixer", "-q", "sset", "Master", step.replace("%+", "%+").replace("%-", "%-")) }
    fun mute() { run("wpctl", "set-mute", "@DEFAULT_AUDIO_SINK@", "toggle") }
    fun network(): String = run("nmcli", "-t", "-f", "NAME,TYPE,DEVICE", "connection", "show", "--active")?.lines()?.firstOrNull()?.substringBefore(':')
        ?.let { "Connected to $it" } ?: "Network status unavailable"
    fun power(action: String) { run("systemctl", action) }
    fun hostname() = run("hostname") ?: "this PC"
}
