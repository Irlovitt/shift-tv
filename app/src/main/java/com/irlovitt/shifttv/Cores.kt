package com.irlovitt.shifttv

import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads emulator cores on demand into Shift's private folder, where Android lets Shift run them.
 * The cores are the libretro builds made for LibretroDroid by the Lemuroid project.
 */
object Cores {
    private const val VERSION = "1.17.0"
    private const val BASE = "https://github.com/Swordfish90/LemuroidCores/raw/$VERSION"

    /** PSP needs extra data files and isn't wired up yet; those games still go to RetroArch. */
    fun builtIn(console: Console) = console.core.isNotEmpty() && console != Console.PSP

    private fun abi(): String =
        if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS.first() else Build.SUPPORTED_32_BIT_ABIS.first()

    private fun dir(context: Context) = File(context.filesDir, "cores/$VERSION").apply { mkdirs() }

    fun file(context: Context, console: Console) = File(dir(context), "lib${console.core}_libretro_android.so")

    fun isInstalled(context: Context, console: Console) = file(context, console).let { it.exists() && it.length() > 100_000 }

    /** Returns the core file, downloading it first if needed. Call off the main thread. */
    fun ensure(context: Context, console: Console, onProgress: (Int) -> Unit): File {
        val dest = file(context, console)
        if (isInstalled(context, console)) return dest
        // Old core versions are removed when Shift moves to a new set.
        File(context.filesDir, "cores").listFiles()?.filter { it.name != VERSION }?.forEach { it.deleteRecursively() }
        val url = "$BASE/lemuroid_core_${console.core}/src/main/jniLibs/${abi()}/${dest.name}"
        val tmp = File(dest.parentFile, dest.name + ".part")
        // GitHub redirects raw files to its file host; HttpURLConnection follows https→https hops.
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "Shift-TV")
        }
        if (conn.responseCode != 200) error("Download failed (${conn.responseCode})")
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var last = -1
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0) {
                        val p = (done * 100 / total).toInt()
                        if (p != last) { last = p; onProgress(p) }
                    }
                }
            }
        }
        conn.disconnect()
        if (tmp.length() < 100_000) { tmp.delete(); error("The download was incomplete") }
        tmp.renameTo(dest)
        return dest
    }

    /** Downloaded emulators, with the consoles each one plays and its size in bytes. */
    fun installed(context: Context): List<Pair<List<Console>, Long>> =
        Console.entries.filter { builtIn(it) && isInstalled(context, it) }
            .groupBy { it.core }
            .map { (_, consoles) -> consoles to file(context, consoles.first()).length() }

    /** Removes an emulator. Saves and saved progress are kept; it downloads again on next play. */
    fun remove(context: Context, console: Console) = file(context, console).delete()

    /** Core settings that suit a TV, taken from Lemuroid's defaults. */
    fun variables(console: Console): Map<String, String> = when (console) {
        Console.N64 -> mapOf("mupen64plus-43screensize" to "320x240", "mupen64plus-FrameDuping" to "True")
        Console.PS1 -> mapOf("pcsx_rearmed_drc" to "disabled")
        Console.GB -> mapOf("gambatte_gb_colorization" to "internal", "gambatte_gb_internal_palette" to "GB - Pocket")
        Console.GBC -> mapOf("gambatte_gbc_color_correction" to "disabled")
        else -> emptyMap()
    }
}
