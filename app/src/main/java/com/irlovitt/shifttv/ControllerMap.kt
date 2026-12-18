package com.irlovitt.shifttv

import android.content.Context
import android.view.KeyEvent
import org.json.JSONObject

/**
 * Which controller button presses which console button, per console. The emulator speaks
 * "RetroPad" (a Super Nintendo-style pad: A right, B bottom, X top, Y left); each console's own
 * button names are shown on top of that so the Controls page reads like the real console.
 */
object ControllerMap {
    // RetroPad buttons, named by Android key codes the emulator understands.
    private const val R_A = KeyEvent.KEYCODE_BUTTON_A
    private const val R_B = KeyEvent.KEYCODE_BUTTON_B
    private const val R_X = KeyEvent.KEYCODE_BUTTON_X
    private const val R_Y = KeyEvent.KEYCODE_BUTTON_Y
    private const val R_L = KeyEvent.KEYCODE_BUTTON_L1
    private const val R_R = KeyEvent.KEYCODE_BUTTON_R1
    private const val R_L2 = KeyEvent.KEYCODE_BUTTON_L2
    private const val R_R2 = KeyEvent.KEYCODE_BUTTON_R2
    private const val R_START = KeyEvent.KEYCODE_BUTTON_START
    private const val R_SELECT = KeyEvent.KEYCODE_BUTTON_SELECT

    /** A console button and the RetroPad button it is. */
    data class ConsoleButton(val label: String, val retro: Int)

    fun buttons(console: Console): List<ConsoleButton> = when (console) {
        Console.NES, Console.GB, Console.GBC -> listOf(b("A", R_A), b("B", R_B), b("Start", R_START), b("Select", R_SELECT))
        Console.SNES -> listOf(b("A", R_A), b("B", R_B), b("X", R_X), b("Y", R_Y), b("L", R_L), b("R", R_R), b("Start", R_START), b("Select", R_SELECT))
        Console.GBA -> listOf(b("A", R_A), b("B", R_B), b("L", R_L), b("R", R_R), b("Start", R_START), b("Select", R_SELECT))
        Console.Genesis -> listOf(b("A", R_Y), b("B", R_B), b("C", R_A), b("X", R_L), b("Y", R_X), b("Z", R_R), b("Start", R_START), b("Mode", R_SELECT))
        Console.MasterSystem, Console.GameGear -> listOf(b("1", R_B), b("2", R_A), b("Start / Pause", R_START))
        Console.PS1, Console.PSP -> listOf(
            b("Cross ✕", R_B), b("Circle ○", R_A), b("Square □", R_Y), b("Triangle △", R_X),
            b("L1", R_L), b("R1", R_R), b("L2", R_L2), b("R2", R_R2), b("Start", R_START), b("Select", R_SELECT),
        )
        Console.N64 -> listOf(b("A", R_B), b("B", R_Y), b("Z", R_L2), b("L", R_L), b("R", R_R), b("Start", R_START))
        Console.Arcade -> listOf(b("Button 1", R_B), b("Button 2", R_A), b("Button 3", R_Y), b("Button 4", R_X), b("Button 5", R_L), b("Button 6", R_R), b("Start", R_START), b("Coin", R_SELECT))
        Console.TG16 -> listOf(b("I", R_A), b("II", R_B), b("Run", R_START), b("Select", R_SELECT))
        Console.Atari2600 -> listOf(b("Fire", R_B), b("Reset", R_START), b("Select", R_SELECT))
        Console.Atari7800 -> listOf(b("Button 1", R_B), b("Button 2", R_A), b("Pause", R_START), b("Reset", R_SELECT))
        Console.Lynx -> listOf(b("A", R_A), b("B", R_B), b("Option 1", R_L), b("Option 2", R_R), b("Pause", R_START))
        Console.NGP -> listOf(b("A", R_B), b("B", R_A), b("Option", R_START))
        // Played in the viewer's own emulator app, which has its own control settings.
        else -> emptyList()
    }

    private fun b(label: String, retro: Int) = ConsoleButton(label, retro)

    /** Buttons a controller can have, in the order they're listed. */
    val physicalButtons = listOf(
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
        KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR,
    )

    /** What a controller button is called (positions as on Xbox-style pads, which Android uses). */
    fun physicalName(code: Int): String = when (code) {
        KeyEvent.KEYCODE_BUTTON_A -> "A (bottom)"
        KeyEvent.KEYCODE_BUTTON_B -> "B (right)"
        KeyEvent.KEYCODE_BUTTON_X -> "X (left)"
        KeyEvent.KEYCODE_BUTTON_Y -> "Y (top)"
        KeyEvent.KEYCODE_BUTTON_L1 -> "Left bumper"
        KeyEvent.KEYCODE_BUTTON_R1 -> "Right bumper"
        KeyEvent.KEYCODE_BUTTON_L2 -> "Left trigger"
        KeyEvent.KEYCODE_BUTTON_R2 -> "Right trigger"
        KeyEvent.KEYCODE_BUTTON_START -> "Start / Menu"
        KeyEvent.KEYCODE_BUTTON_SELECT -> "Select / View"
        KeyEvent.KEYCODE_BUTTON_THUMBL -> "Left stick press"
        KeyEvent.KEYCODE_BUTTON_THUMBR -> "Right stick press"
        else -> KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
    }

    /** Default: buttons in the same place as on a Super Nintendo pad. */
    private fun default(code: Int): Int = when (code) {
        KeyEvent.KEYCODE_BUTTON_A -> R_B
        KeyEvent.KEYCODE_BUTTON_B -> R_A
        KeyEvent.KEYCODE_BUTTON_X -> R_Y
        KeyEvent.KEYCODE_BUTTON_Y -> R_X
        else -> code
    }

    private fun prefs(context: Context) = context.getSharedPreferences("shifttv", Context.MODE_PRIVATE)
    private fun key(console: Console) = "pad_map_" + console.name

    /** Custom assignments for a console: controller button → RetroPad button. */
    fun custom(context: Context, console: Console): Map<Int, Int> = runCatching {
        val j = JSONObject(prefs(context).getString(key(console), null) ?: return emptyMap())
        j.keys().asSequence().associate { it.toInt() to j.getInt(it) }
    }.getOrDefault(emptyMap())

    /** The RetroPad button a controller button presses in this console's games. */
    fun retroFor(map: Map<Int, Int>, physical: Int): Int = map[physical] ?: default(physical)

    /** The controller button that presses [retro] right now. */
    fun physicalFor(map: Map<Int, Int>, retro: Int): Int? =
        physicalButtons.firstOrNull { retroFor(map, it) == retro }

    /** Makes [physical] press [retro]; the button that did that before takes over [physical]'s old job (a swap). */
    fun assign(context: Context, console: Console, physical: Int, retro: Int) {
        val map = custom(context, console).toMutableMap()
        val oldJob = retroFor(map, physical)
        val oldOwner = physicalFor(map, retro)
        map[physical] = retro
        if (oldOwner != null && oldOwner != physical) map[oldOwner] = oldJob
        save(context, console, map)
    }

    fun reset(context: Context, console: Console) = prefs(context).edit().remove(key(console)).apply()

    private fun save(context: Context, console: Console, map: Map<Int, Int>) {
        val j = JSONObject()
        map.forEach { (k, v) -> j.put(k.toString(), v) }
        prefs(context).edit().putString(key(console), j.toString()).apply()
    }
}
