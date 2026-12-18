package com.irlovitt.shifttv

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/** What Shift knows about a game beyond its file: description, year and pictures. */
data class GameInfo(
    val name: String,
    val description: String?,
    val year: String?,
    val imageUrl: String?,
    val wikiUrl: String?,
)

/**
 * Game details from free sources: box art from libretro-thumbnails (matched by name even when the
 * file name isn't exact) and the description and year from Wikipedia. Everything is cached on the TV.
 */
object GameMeta {
    private const val UA = "Shift-TV/1.0 (https://github.com/Irlovitt/shift-tv)"
    private const val THUMBS = "https://thumbnails.libretro.com/"

    /** How Wikipedia names each console, to find the right article. */
    private fun wikiConsole(c: Console) = when (c) {
        Console.NES -> "NES"
        Console.SNES -> "Super NES"
        Console.N64 -> "Nintendo 64"
        Console.GB, Console.GBC -> "Game Boy"
        Console.GBA -> "Game Boy Advance"
        Console.Genesis -> "Sega Genesis"
        Console.MasterSystem -> "Master System"
        Console.GameGear -> "Game Gear"
        Console.PS1 -> "PlayStation"
        Console.PSP -> "PSP"
        Console.Arcade -> "arcade"
        Console.TG16 -> "TurboGrafx-16"
        Console.Atari2600 -> "Atari 2600"
        Console.Atari7800 -> "Atari 7800"
        Console.Lynx -> "Atari Lynx"
        Console.NGP -> "Neo Geo Pocket Color"
        Console.DS -> "Nintendo DS"
        Console.Saturn -> "Sega Saturn"
        Console.Dreamcast -> "Dreamcast"
        Console.PS2 -> "PlayStation 2"
        Console.GameCube -> "GameCube"
        Console.Wii -> "Wii"
    }

    private fun key(game: Game) = (game.console.name + "_" + GameLibrary.cleanTitle(game.title)).replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun get(url: String): String? = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000; readTimeout = 15_000; setRequestProperty("User-Agent", UA)
        }
        if (conn.responseCode != 200) null else conn.inputStream.use { it.readBytes().decodeToString() }
    }.getOrNull()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** Description and year from Wikipedia. Cached; call off the main thread. */
    fun info(context: Context, game: Game): GameInfo {
        val title = GameLibrary.cleanTitle(game.title)
        val cache = File(File(context.filesDir, "meta").apply { mkdirs() }, key(game) + ".json")
        if (cache.exists()) runCatching { return parse(JSONObject(cache.readText()), title) }

        val search = get("https://en.wikipedia.org/w/rest.php/v1/search/page?limit=6&q=" + enc("$title ${wikiConsole(game.console)} video game"))
        val pages = search?.let { runCatching { JSONObject(it).getJSONArray("pages") }.getOrNull() }
        var pick: String? = null
        if (pages != null) {
            val candidates = (0 until pages.length()).map { pages.getJSONObject(it) }
            val norm = normalize(title)
            pick = (
                candidates.firstOrNull { normalize(it.optString("title")).startsWith(norm) && it.optString("description").contains("video game", true) }
                    ?: candidates.firstOrNull { it.optString("description").contains("video game", true) }
                )?.optString("key")
        }
        val summary = pick?.let { get("https://en.wikipedia.org/api/rest_v1/page/summary/" + enc(it)) }
        val json = summary?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        if (summary != null || search != null) cache.writeText(json.toString())
        return parse(json, title)
    }

    private fun parse(j: JSONObject, fallback: String): GameInfo {
        val desc = j.optString("description").takeIf { it.isNotBlank() }
        return GameInfo(
            name = j.optString("title").ifBlank { fallback },
            description = j.optString("extract").takeIf { it.isNotBlank() },
            year = desc?.let { Regex("\\b(19|20)\\d{2}\\b").find(it)?.value },
            imageUrl = j.optJSONObject("originalimage")?.optString("source") ?: j.optJSONObject("thumbnail")?.optString("source"),
            wikiUrl = j.optJSONObject("content_urls")?.optJSONObject("desktop")?.optString("page"),
        )
    }

    private fun normalize(s: String) = s.lowercase().replace(Regex("[^a-z0-9]"), "")

    /** Box art: libretro by exact name, then the closest name in its list, then Wikipedia's picture. */
    fun boxArt(context: Context, game: Game, maxPx: Int = 400): ImageBitmap? {
        val dir = File(context.cacheDir, "boxart").apply { mkdirs() }
        val file = File(dir, key(game) + ".img")
        val miss = File(dir, key(game) + ".miss")
        if (!file.exists() && !miss.exists()) {
            val system = enc(game.console.thumbs)
            val exact = game.title.replace(Regex("[&*/:`<>?\\\\|\"]"), "_")
            val urls = listOfNotNull(
                "$THUMBS$system/Named_Boxarts/${enc(exact)}.png",
                closestThumb(context, game)?.let { "$THUMBS$system/Named_Boxarts/${enc(it)}" },
                info(context, game).imageUrl,
            )
            val ok = urls.any { url -> download(url, file) }
            if (!ok) miss.createNewFile()
        }
        if (!file.exists()) return null
        return decode(file, maxPx)
    }

    private fun download(url: String, dest: File): Boolean = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000; readTimeout = 15_000; setRequestProperty("User-Agent", UA)
        }
        if (conn.responseCode != 200) return@runCatching false
        conn.inputStream.use { i -> dest.outputStream().use { i.copyTo(it) } }
        dest.length() > 0
    }.getOrDefault(false)

    private fun decode(file: File, maxPx: Int): ImageBitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxPx || bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    }.getOrNull()

    /** Finds the libretro box art whose name best matches the game, preferring USA releases. */
    private fun closestThumb(context: Context, game: Game): String? {
        val listFile = File(File(context.cacheDir, "thumbindex").apply { mkdirs() }, game.console.name + ".txt")
        val names = if (listFile.exists() && System.currentTimeMillis() - listFile.lastModified() < 30L * 86_400_000) {
            listFile.readLines()
        } else {
            val html = get("$THUMBS${enc(game.console.thumbs)}/Named_Boxarts/") ?: return null
            Regex("href=\"([^\"]+\\.png)\"").findAll(html).map { URLDecoder.decode(it.groupValues[1], "UTF-8") }
                .map { it.substringAfterLast('/') }.distinct().toList()
                .also { listFile.writeText(it.joinToString("\n")) }
        }
        val want = normalize(GameLibrary.cleanTitle(game.title))
        val matches = names.filter { normalize(GameLibrary.cleanTitle(it.removeSuffix(".png"))) == want }
        return matches.firstOrNull { it.contains("(USA") } ?: matches.firstOrNull { it.contains("World") } ?: matches.firstOrNull()
    }
}
