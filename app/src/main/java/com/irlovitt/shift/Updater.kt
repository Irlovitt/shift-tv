package com.irlovitt.shift

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** A newer Shift build published on GitHub. */
data class UpdateInfo(val versionCode: Int, val apkUrl: String)

/**
 * Keeps Shift up to date from the repository's "latest" release.
 *
 * Shift checks GitHub on start and every few hours, downloads the new APK when you choose Update,
 * and hands it to Android's installer. Android asks you to confirm each install.
 */
object Updater {
    private const val RELEASE_API = "https://api.github.com/repos/Irlovitt/shift-tv/releases/tags/latest"

    fun installedVersionCode(context: Context): Int = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
    }.getOrDefault(0)

    /** Returns the published build when it is newer than this one. Call off the main thread. */
    fun check(context: Context): UpdateInfo? = runCatching {
        val conn = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Shift-TV-updater")
        }
        val json = conn.inputStream.use { JSONObject(it.readBytes().decodeToString()) }
        conn.disconnect()
        val published = Regex("versionCode:\\s*(\\d+)").find(json.optString("body"))?.groupValues?.get(1)?.toInt()
            ?: return@runCatching null
        val assets = json.optJSONArray("assets") ?: return@runCatching null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name") == "shift.apk" }
            ?.optString("browser_download_url")
            ?: return@runCatching null
        if (published > installedVersionCode(context)) UpdateInfo(published, apk) else null
    }.getOrNull()

    /** Downloads the APK and starts Android's install prompt. Call off the main thread. */
    fun downloadAndInstall(context: Context, update: UpdateInfo, onProgress: (Int) -> Unit): Boolean = runCatching {
        val file = File(context.cacheDir, "shift-update.apk")
        val conn = (URL(update.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Shift-TV-updater")
        }
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    done += n
                    if (total > 0) onProgress((done * 100 / total).toInt())
                }
            }
        }
        conn.disconnect()

        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply { setAppPackageName(context.packageName) }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            file.inputStream().use { input ->
                session.openWrite("shift.apk", 0, file.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val status = PendingIntent.getBroadcast(context, sessionId, Intent(context, UpdateStatusReceiver::class.java), flags)
            session.commit(status.intentSender)
        }
        true
    }.getOrDefault(false)
}

/** Shows Android's install confirmation when the installer asks for it. */
class UpdateStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1) == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(confirm) }
        }
    }
}
