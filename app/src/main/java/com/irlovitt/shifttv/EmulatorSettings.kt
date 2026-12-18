package com.irlovitt.shifttv

import android.content.Context

/**
 * Settings for Shift's built-in emulators that are worth changing on a TV, per console.
 * Each is a libretro core option; Shift's defaults come first in each list.
 */
object EmulatorSettings {
    class Option(val key: String, val label: String, val help: String, val choices: List<Pair<String, String>>)

    fun options(console: Console): List<Option> = when (console) {
        Console.N64 -> listOf(
            Option("mupen64plus-rsp-plugin", "Sound and graphics processor",
                "If a game has no music or sound, try Accurate. It's slower.",
                listOf("hle" to "Fast (default)", "cxd4" to "Accurate (fixes missing music, slower)", "parallel" to "ParaLLEl (accurate, needs a fast TV)")),
            Option("mupen64plus-cpucore", "CPU emulation", "Use Compatible if a game crashes or freezes.",
                listOf("dynamic_recompiler" to "Fast (default)", "cached_interpreter" to "Compatible (slower)")),
            Option("mupen64plus-43screensize", "Picture resolution", "Higher looks sharper but can slow games down.",
                listOf("320x240" to "Original (default)", "640x480" to "2x", "960x720" to "3x")),
            Option("mupen64plus-FrameDuping", "Smooth slowdowns", "Repeats frames when the TV can't keep up, so sound doesn't stutter.",
                listOf("True" to "On (default)", "False" to "Off")),
        )
        Console.PS1 -> listOf(
            Option("pcsx_rearmed_drc", "CPU emulation", "Fast runs much quicker but a few games misbehave with it.",
                listOf("disabled" to "Compatible (default)", "enabled" to "Fast")),
        )
        Console.GB -> listOf(
            Option("gambatte_gb_internal_palette", "Game Boy colors", "The green tint of the original screen, or other palettes.",
                listOf("GB - Pocket" to "Pocket gray (default)", "GB - DMG" to "Original green", "GB - Light" to "Light")),
        )
        else -> emptyList()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("shifttv_core_options", Context.MODE_PRIVATE)
    fun get(c: Context, console: Console, key: String): String? = prefs(c).getString("${console.name}|$key", null)
    fun set(c: Context, console: Console, key: String, value: String?) =
        prefs(c).edit().apply { if (value == null) remove("${console.name}|$key") else putString("${console.name}|$key", value) }.apply()

    /** Other emulator apps that may still be running and holding memory a game needs. */
    private val heavyApps = listOf("com.virtualapplications.play", "com.retroarch", "com.retroarch.aarch64", "com.retroarch.ra32")

    /** Frees memory before a built-in game starts by closing other emulator apps (needs one-press setup). Call off the main thread. */
    fun freeMemory(c: Context) {
        if (!SelfSetup.isSetUp(c)) return
        val running = heavyApps.filter { runCatching { c.packageManager.getPackageInfo(it, 0) }.isSuccess }
        if (running.isNotEmpty()) SelfSetup.shell(c, *running.map { "am force-stop $it" }.toTypedArray())
    }

    /** Shift's defaults with the viewer's changes on top. */
    fun variables(c: Context, console: Console): Map<String, String> {
        val base = Cores.variables(console).toMutableMap()
        options(console).forEach { o -> get(c, console, o.key)?.let { base[o.key] = it } }
        return base
    }
}
