package com.irlovitt.shifttv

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
    private fun prefs(c: Context) = c.getSharedPreferences("shifttv_emulators", Context.MODE_PRIVATE)
    private fun map(c: Context) = runCatching { JSONObject(prefs(c).getString("map", "{}")!!) }.getOrDefault(JSONObject())

    /** Your chosen app for [console], if any. */
    fun custom(c: Context, console: Console): String? = map(c).optString(console.name).ifBlank { null }?.takeIf { it != RETROARCH && installed(c, it) }

    /** Marks a console as played through RetroArch instead. */
    const val RETROARCH = "retroarch"
    fun usesRetroArch(c: Context, console: Console) = map(c).optString(console.name) == RETROARCH

    /** The app Shift uses for [console]: yours, else the one Shift installed for it. */
    fun get(c: Context, console: Console): String? = custom(c, console) ?: defaults[console]?.packageName?.takeIf { installed(c, it) }

    /** Free, open-source emulator apps Shift installs by itself for consoles it can't run built in. */
    class DefaultApp(val packageName: String, val name: String, val url: () -> String)

    val defaults: Map<Console, DefaultApp> = mapOf(
        Console.PS2 to DefaultApp("com.virtualapplications.play", "Play!") { playUrl() },
    )

    /** The newest stable Play! build from its official site. Call off the main thread. */
    private fun playUrl(): String = runCatching {
        val base = "https://purei.org/downloads/play/stable/"
        val conn = (java.net.URL(base).openConnection() as java.net.HttpURLConnection).apply { connectTimeout = 8_000; readTimeout = 15_000 }
        val html = conn.inputStream.use { it.readBytes().decodeToString() }
        val newest = Regex("href=\"(\\d+)\\.(\\d+)/\"").findAll(html).map { m -> m.groupValues[1].toInt() to m.groupValues[2].toInt() }
            .maxWithOrNull(compareBy({ it.first }, { it.second })) ?: error("no versions")
        "$base${newest.first}.${newest.second}/Play-release.apk"
    }.getOrDefault("https://purei.org/downloads/play/stable/0.70/Play-release.apk")

    /** Screens known to start a game handed to them. */
    private val knownActivities = mapOf("com.virtualapplications.play" to "com.virtualapplications.play.MainActivity")

    fun needsInstall(c: Context, console: Console) = get(c, console) == null && defaults[console] != null

    /** Downloads and installs the console's default emulator app. Call off the main thread. */
    fun installDefault(c: Context, console: Console, onProgress: (Int) -> Unit): Boolean = runCatching {
        val app = defaults[console] ?: return false
        val apk = AppDownloads.download(c, app.url(), "emulator.apk", onProgress)
        AppDownloads.install(c, apk, app.packageName)
        true
    }.getOrDefault(false)

    fun set(c: Context, console: Console, pkg: String?) {
        val m = map(c)
        if (pkg == null) m.remove(console.name) else m.put(console.name, pkg)
        prefs(c).edit().putString("map", m.toString()).apply()
    }

    fun all(c: Context): List<Pair<Console, String>> = Console.entries.mapNotNull { con -> custom(c, con)?.let { con to it } }

    /** What plays [console] now, in words. */
    fun describe(c: Context, console: Console): String = when {
        custom(c, console) != null -> appName(c, custom(c, console)!!)
        usesRetroArch(c, console) -> "RetroArch"
        Cores.builtIn(console) -> "Built in"
        get(c, console) != null -> appName(c, get(c, console)!!)
        defaults[console] != null -> "${defaults.getValue(console).name} (installs on first play)"
        else -> "RetroArch"
    }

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
        // Emulators that only accept some file names (Play! wants .iso/.bin/.cso, lowercase) still take
        // the game when it's sent straight to their main screen, so try that first for known apps.
        knownActivities[pkg]?.let { cls ->
            if (runCatching { c.startActivity(Intent(view).setClassName(pkg, cls)) }.isSuccess) return true
        }
        if (view.resolveActivity(c.packageManager) != null && runCatching { c.startActivity(view) }.isSuccess) return true
        view.setDataAndType(uri, "*/*")
        if (view.resolveActivity(c.packageManager) != null && runCatching { c.startActivity(view) }.isSuccess) return true
        // Many emulators also read a game sent to their launcher screen.
        c.packageManager.getLaunchIntentForPackage(pkg)?.component?.let { comp ->
            if (runCatching { c.startActivity(Intent(view).setComponent(comp)) }.isSuccess) return true
        }
        // The app doesn't take files directly: open it so the game can be picked inside.
        return InstalledApps.launch(c, pkg)
    }
}
