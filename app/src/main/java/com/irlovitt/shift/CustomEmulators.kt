package com.irlovitt.shift

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File

/**
 * Emulator apps the viewer chose for a console (for example NetherSX2 or Play! for PlayStation 2,
 * Dolphin for GameCube and Wii). Shift hands the game file to the app so it starts right away.
 */
object CustomEmulators {
    private fun prefs(c: Context) = c.getSharedPreferences("shift_emulators", Context.MODE_PRIVATE)
    private fun map(c: Context) = runCatching { JSONObject(prefs(c).getString("map", "{}")!!) }.getOrDefault(JSONObject())

    fun get(c: Context, console: Console): String? = map(c).optString(console.name).ifBlank { null }?.takeIf { installed(c, it) }

    fun set(c: Context, console: Console, pkg: String?) {
        val m = map(c)
        if (pkg == null) m.remove(console.name) else m.put(console.name, pkg)
        prefs(c).edit().putString("map", m.toString()).apply()
    }

    fun all(c: Context): List<Pair<Console, String>> = Console.entries.mapNotNull { con -> get(c, con)?.let { con to it } }

    private fun installed(c: Context, pkg: String) = runCatching { c.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    fun appName(c: Context, pkg: String): String = runCatching {
        c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    /** Installed apps you can open, as (package, name). */
    fun apps(c: Context): List<Pair<String, String>> {
        val pm = c.packageManager
        return listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER).flatMap { cat ->
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), 0).map { it.activityInfo.packageName }
        }.distinct().filter { it != c.packageName }.map { it to appName(c, it) }.sortedBy { it.second.lowercase() }
    }

    /** Opens [game] in its console's chosen app. Falls back to just opening the app. */
    fun launch(c: Context, game: Game): Boolean {
        val pkg = get(c, game.console) ?: return false
        val uri: Uri = if (game.path.startsWith("content://")) Uri.parse(game.path)
        else runCatching { FileProvider.getUriForFile(c, "${c.packageName}.files", File(game.path)) }.getOrElse { Uri.fromFile(File(game.path)) }
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/octet-stream")
            .setPackage(pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // Common ways emulators accept a game to start: AetherSX2/NetherSX2, Dolphin, RetroArch-style.
            .putExtra("bootPath", game.path)
            .putExtra("AutoStartFile", game.path)
            .putExtra("ROM", game.path)
        if (view.resolveActivity(c.packageManager) != null && runCatching { c.startActivity(view) }.isSuccess) return true
        view.setDataAndType(uri, "*/*")
        if (view.resolveActivity(c.packageManager) != null && runCatching { c.startActivity(view) }.isSuccess) return true
        // The app doesn't take files directly: open it so the game can be picked inside.
        return InstalledApps.launch(c, pkg)
    }
}
