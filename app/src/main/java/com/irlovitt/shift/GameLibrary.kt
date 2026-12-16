package com.irlovitt.shift

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * A console Shift can play through RetroArch. [core] is the libretro core file name; [coreName] is
 * how it's listed in RetroArch's Core Downloader; [thumbs] is the libretro-thumbnails system name.
 */
enum class Console(
    val label: String,
    val core: String,
    val coreName: String,
    val thumbs: String,
    val folders: List<String>,
    val extensions: List<String>,
) {
    NES("NES", "fceumm", "Nintendo - NES / Famicom (FCEUmm)", "Nintendo - Nintendo Entertainment System",
        listOf("nes", "famicom"), listOf("nes", "fds", "unf")),
    SNES("Super Nintendo", "snes9x", "Nintendo - SNES / SFC (Snes9x - Current)", "Nintendo - Super Nintendo Entertainment System",
        listOf("snes", "sfc", "supernintendo", "superfamicom"), listOf("sfc", "smc")),
    N64("Nintendo 64", "mupen64plus_next_gles3", "Nintendo - Nintendo 64 (Mupen64Plus-Next GLES3)", "Nintendo - Nintendo 64",
        listOf("n64", "nintendo64"), listOf("n64", "z64", "v64")),
    GB("Game Boy", "gambatte", "Nintendo - Game Boy / Color (Gambatte)", "Nintendo - Game Boy",
        listOf("gb", "gameboy"), listOf("gb")),
    GBC("Game Boy Color", "gambatte", "Nintendo - Game Boy / Color (Gambatte)", "Nintendo - Game Boy Color",
        listOf("gbc", "gameboycolor"), listOf("gbc")),
    GBA("Game Boy Advance", "mgba", "Nintendo - Game Boy Advance (mGBA)", "Nintendo - Game Boy Advance",
        listOf("gba", "gameboyadvance"), listOf("gba")),
    Genesis("Genesis", "genesis_plus_gx", "Sega - MS/GG/MD/CD (Genesis Plus GX)", "Sega - Mega Drive - Genesis",
        listOf("genesis", "megadrive", "md"), listOf("md", "gen", "smd")),
    MasterSystem("Master System", "genesis_plus_gx", "Sega - MS/GG/MD/CD (Genesis Plus GX)", "Sega - Master System - Mark III",
        listOf("mastersystem", "sms"), listOf("sms")),
    GameGear("Game Gear", "genesis_plus_gx", "Sega - MS/GG/MD/CD (Genesis Plus GX)", "Sega - Game Gear",
        listOf("gamegear", "gg"), listOf("gg")),
    PS1("PlayStation", "pcsx_rearmed", "Sony - PlayStation (PCSX ReARMed)", "Sony - PlayStation",
        listOf("ps1", "psx", "playstation", "psone"), listOf("pbp")),
    PSP("PSP", "ppsspp", "Sony - PlayStation Portable (PPSSPP)", "Sony - PlayStation Portable",
        listOf("psp"), listOf("cso")),
    Arcade("Arcade", "fbneo", "Arcade (FinalBurn Neo)", "FBNeo - Arcade Games",
        listOf("arcade", "fbneo", "mame", "neogeo"), emptyList()),
    TG16("TurboGrafx-16", "mednafen_pce_fast", "NEC - PC Engine / CD (Beetle PCE FAST)", "NEC - PC Engine - TurboGrafx 16",
        listOf("tg16", "turbografx16", "turbografx", "pce", "pcengine"), listOf("pce", "sgx")),
    Atari2600("Atari 2600", "stella", "Atari - 2600 (Stella)", "Atari - 2600", listOf("atari2600", "2600", "a2600"), listOf("a26")),
    Atari7800("Atari 7800", "prosystem", "Atari - 7800 (ProSystem)", "Atari - 7800", listOf("atari7800", "7800", "a7800"), listOf("a78")),
    Lynx("Atari Lynx", "handy", "Atari - Lynx (Handy)", "Atari - Lynx", listOf("lynx", "atarilynx"), listOf("lnx")),
    NGP("Neo Geo Pocket", "mednafen_ngp", "SNK - Neo Geo Pocket / Color (Beetle NeoPop)", "SNK - Neo Geo Pocket Color",
        listOf("ngp", "ngpc", "neogeopocket"), listOf("ngp", "ngpc")),
    // Consoles too demanding for Shift's built-in emulation: play them with an emulator app you add.
    DS("Nintendo DS", "", "", "Nintendo - Nintendo DS", listOf("nds", "ds", "nintendods"), listOf("nds")),
    Saturn("Saturn", "", "", "Sega - Saturn", listOf("saturn", "segasaturn"), emptyList()),
    Dreamcast("Dreamcast", "", "", "Sega - Dreamcast", listOf("dreamcast", "dc"), listOf("gdi", "cdi")),
    PS2("PlayStation 2", "", "", "Sony - PlayStation 2", listOf("ps2", "playstation2"), listOf("cso")),
    GameCube("GameCube", "", "", "Nintendo - GameCube", listOf("gc", "gamecube", "ngc"), listOf("gcm", "ciso", "rvz")),
    Wii("Wii", "", "", "Nintendo - Wii", listOf("wii"), listOf("wbfs", "wad", "rvz"));

    companion object {
        /** File types a console folder may hold even though they're shared between consoles. */
        val sharedExtensions = setOf("zip", "7z", "cue", "chd", "iso", "bin", "m3u")
    }
}

data class Game(val title: String, val path: String, val console: Console)

object GameLibrary {
    private const val ACTIVITY = "com.retroarch.browser.retroactivity.RetroActivityFuture"
    private val packages = listOf("com.retroarch.aarch64", "com.retroarch", "com.retroarch.ra32")

    /** The installed RetroArch package, if any. */
    fun retroArch(context: Context): String? = packages.firstOrNull {
        runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess
    }

    fun hasStorageAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** Opens Android's "All files access" page for Shift. Returns false where Fire OS hides it. */
    fun requestStorageAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val intents = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )
        return intents.any { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
    }

    /** USB drives plus a Games or ROMs folder on the TV's own storage. */
    fun roots(context: Context): List<File> {
        val sm = context.getSystemService(StorageManager::class.java)
        val removable = sm?.storageVolumes.orEmpty().filter { it.isRemovable }.mapNotNull { v ->
            if (Build.VERSION.SDK_INT >= 30) v.directory
            else runCatching { File(v.javaClass.getMethod("getPath").invoke(v) as String) }.getOrNull()
        }
        val internal = Environment.getExternalStorageDirectory()
        val local = listOf("Games", "ROMs", "roms").map { File(internal, it) }.filter { it.isDirectory }
        return (removable + local).distinct()
    }

    /** Walks the roots and recognizes games by folder name, then by file type. */
    /** A file or folder, either a plain path or a document from a drive picked in the folder picker. */
    private class Node(val name: String, val isDir: Boolean, val location: String, val list: () -> List<Node>)

    private fun fileNode(f: File): Node = Node(f.name, f.isDirectory, f.absolutePath) { f.listFiles().orEmpty().map(::fileNode) }

    private fun docNode(context: Context, tree: Uri, docId: String, name: String, isDir: Boolean): Node =
        Node(name, isDir, DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString()) {
            Docs.children(context, tree, docId).map { docNode(context, tree, it.id, it.name, it.isDir) }
        }

    /** Drives the viewer picked in the folder picker (works without All files access). */
    fun pickedDrives(context: Context): List<Uri> =
        context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }

    fun hasAnyAccess(context: Context) = hasStorageAccess(context) || pickedDrives(context).isNotEmpty()

    /** Intent for the folder picker, opened on the USB drive where Android allows that. */
    fun pickDriveIntent(context: Context): Intent {
        val sm = context.getSystemService(StorageManager::class.java)
        val usb = sm?.storageVolumes.orEmpty().firstOrNull { it.isRemovable }
        val intent = if (usb != null && Build.VERSION.SDK_INT >= 29) usb.createOpenDocumentTreeIntent() else Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        return intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }

    /** Walks USB drives and picked drives and recognizes games by folder name, then by file type. */
    fun scan(context: Context): List<Game> {
        val games = mutableListOf<Game>()
        fun walk(dir: Node, depth: Int, hint: Console?) {
            if (depth > 5 || games.size > 5000) return
            val children = runCatching { dir.list() }.getOrDefault(emptyList())
            val discFolders = mutableSetOf<String>()
            // Multi-disc sets: prefer an .m3u, otherwise one .cue per game; skip the .bin tracks.
            val names = children.map { it.name.lowercase() }.toSet()
            for (f in children.sortedBy { it.name.lowercase() }) {
                val name = f.name
                if (name.startsWith(".") || name.equals("Android", true) || name.equals("LOST.DIR", true)) continue
                if (f.isDir) {
                    val key = name.lowercase().replace(Regex("[^a-z0-9]"), "")
                    walk(f, depth + 1, Console.entries.firstOrNull { key in it.folders } ?: hint)
                    continue
                }
                val ext = name.substringAfterLast('.', "").lowercase()
                val base = name.substringBeforeLast('.')
                if (ext == "bin" && ("${base.lowercase()}.cue" in names || hint != Console.Genesis)) continue
                if (ext in setOf("cue", "chd", "pbp") && names.any { it.endsWith(".m3u") && base.lowercase().startsWith(it.removeSuffix(".m3u")) }) continue
                val console = when {
                    hint != null && (ext in hint.extensions || ext in Console.sharedExtensions) -> hint
                    else -> Console.entries.firstOrNull { ext in it.extensions }
                } ?: continue
                val title = cleanTitle(base)
                if (discFolders.add(title) || console != Console.PS1) games += Game(base, f.location, console)
            }
        }
        if (hasStorageAccess(context)) roots(context).forEach { walk(fileNode(it), 0, null) }
        pickedDrives(context).forEach { tree ->
            val rootId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return@forEach
            walk(docNode(context, tree, rootId, "", true), 0, null)
        }
        // The same game can be reachable both ways; keep one.
        return games.distinctBy { it.console.name + "/" + it.title }
    }

    /** "Super Mario World (USA) [!]" → "Super Mario World". */
    fun cleanTitle(base: String): String =
        base.replace(Regex("\\s*[\\[(][^\\])]*[\\])]"), "").replace('_', ' ').trim().ifEmpty { base }

    /** Starts the game straight in RetroArch with the right core; RetroArch's menu stays out of the way. */
    fun launch(context: Context, game: Game): Boolean {
        val pkg = retroArch(context) ?: return false
        if (game.console.core.isEmpty()) return false
        if (game.path.startsWith("content://")) return false
        val intent = Intent(Intent.ACTION_MAIN)
            .setComponent(ComponentName(pkg, ACTIVITY))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra("ROM", game.path)
            .putExtra("LIBRETRO", "/data/data/$pkg/cores/${game.console.core}_libretro_android.so")
            .putExtra("CONFIGFILE", "${Environment.getExternalStorageDirectory()}/Android/data/$pkg/files/retroarch.cfg")
            .putExtra("QUITFOCUS", "")
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    fun openRetroArch(context: Context) = retroArch(context)?.let { InstalledApps.launch(context, it) } ?: false

    // Box art from the libretro-thumbnails project, cached on the TV.
    fun boxArt(context: Context, game: Game): ImageBitmap? {
        val dir = File(context.cacheDir, "boxart").apply { mkdirs() }
        val key = (game.console.name + "_" + game.title).replace(Regex("[^A-Za-z0-9._-]"), "_")
        val file = File(dir, "$key.png")
        val miss = File(dir, "$key.miss")
        if (!file.exists() && !miss.exists()) {
            val safe = game.title.replace(Regex("[&*/:`<>?\\\\|\"]"), "_")
            val url = "https://thumbnails.libretro.com/" + enc(game.console.thumbs) + "/Named_Boxarts/" + enc(safe) + ".png"
            val ok = runCatching {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 15000 }
                if (conn.responseCode == 200) { conn.inputStream.use { i -> file.outputStream().use { i.copyTo(it) } }; true } else false
            }.getOrDefault(false)
            if (!ok) miss.createNewFile()
        }
        if (!file.exists()) return null
        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
        return runCatching { BitmapFactory.decodeFile(file.path, opts)?.asImageBitmap() }.getOrNull()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
