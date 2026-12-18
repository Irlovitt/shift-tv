package com.irlovitt.shifttv

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads and installs apps for Shift: RetroArch from its official build server, and Shift's
 * own updates. Android shows one confirmation per install; that can't be skipped.
 */
object AppDownloads {
    private const val RETROARCH_STABLE = "https://buildbot.libretro.com/stable/"
    private const val RETROARCH_NIGHTLY = "https://buildbot.libretro.com/nightly/android/RetroArch.apk"

    /**
     * The newest stable universal RetroArch APK (it uses 64-bit where the TV supports it).
     * Falls back to the nightly build if the stable list can't be read. Call off the main thread.
     */
    fun retroArchUrl(): String = runCatching {
        val html = open(RETROARCH_STABLE).inputStream.use { it.readBytes().decodeToString() }
        val newest = Regex("href=\"(\\d+)\\.(\\d+)\\.(\\d+)/\"").findAll(html)
            .map { m -> m.groupValues.drop(1).map { it.toInt() } }
            .maxWithOrNull(compareBy({ it[0] }, { it[1] }, { it[2] }))
            ?: return@runCatching RETROARCH_NIGHTLY
        "$RETROARCH_STABLE${newest.joinToString(".")}/android/RetroArch.apk"
    }.getOrDefault(RETROARCH_NIGHTLY)

    /** Downloads [url] to the app's cache, reporting 0-100. Call off the main thread. */
    fun download(context: Context, url: String, fileName: String, onProgress: (Int) -> Unit): File {
        val file = File(context.cacheDir, fileName)
        val conn = open(url)
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                var last = -1
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    done += n
                    if (total > 0) {
                        val pct = (done * 100 / total).toInt()
                        if (pct != last) { last = pct; onProgress(pct) }
                    }
                }
            }
        }
        conn.disconnect()
        return file
    }

    /** Installs an APK: silently through ADB when set up, otherwise through Android's installer, which asks to confirm. Call off the main thread. */
    /** How an install through Android's installer ended. */
    data class Outcome(val sessionId: Int, val ok: Boolean, val message: String?)

    /** The latest install outcome, from [UpdateStatusReceiver]. */
    val outcomes = kotlinx.coroutines.flow.MutableStateFlow<Outcome?>(null)

    /** Installed through ADB with no confirmation (Shift TV itself restarts when that works). */
    const val SILENT = -1

    /** Whether Android lets Shift TV install apps without one-press setup. */
    fun canInstall(context: Context) =
        runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    /** Opens the screen where Shift TV can be allowed to install apps. */
    fun openInstallPermission(context: Context) {
        listOf(
            Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
            Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
        ).any { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
    }

    /** Gives up on an install that hasn't finished, so it can be started again. */
    fun abandon(context: Context, sessionId: Int) {
        if (sessionId >= 0) runCatching { context.packageManager.packageInstaller.abandonSession(sessionId) }
    }

    /** Returns [SILENT] or the installer session, whose outcome arrives in [outcomes]. */
    fun install(context: Context, apk: File, packageName: String? = null): Int {
        // With one-press setup done, install directly with no confirmation screen.
        if (SelfSetup.silentInstall(context, apk, packageName)) return SILENT
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        packageName?.let { params.setAppPackageName(it) }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val status = PendingIntent.getBroadcast(context, sessionId, Intent(context, UpdateStatusReceiver::class.java), flags)
            session.commit(status.intentSender)
        }
        return sessionId
    }

    /** Opens an Amazon Appstore app page so the viewer can press Get. */
    fun openAppstorePage(context: Context, packageName: String, fallbackSearch: String) {
        val page = Intent(Intent.ACTION_VIEW, Uri.parse("amzn://apps/android?p=$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(page) }.isFailure) openAppstoreSearch(context, fallbackSearch)
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Shift-TV")
        }
}
