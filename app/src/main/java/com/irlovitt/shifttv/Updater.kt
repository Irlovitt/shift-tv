package com.irlovitt.shifttv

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
            .firstOrNull { it.optString("name") == "shifttv.apk" }
            ?.optString("browser_download_url")
            ?: return@runCatching null
        if (published > installedVersionCode(context)) UpdateInfo(published, apk) else null
    }.getOrNull()

    /** Downloads the APK and starts the install; null if the download failed. Call off the main thread. */
    fun downloadAndInstall(context: Context, update: UpdateInfo, canceled: () -> Boolean = { false }, onProgress: (Int) -> Unit): Int? = runCatching {
        val file = AppDownloads.download(context, update.apkUrl, "shifttv-update.apk", onProgress)
        if (canceled()) return null
        AppDownloads.install(context, file, context.packageName)
    }.getOrNull()

    /** Runs updates outside any screen, so closing the Quick panel doesn't strand one half-done. */
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
    @Volatile var job: kotlinx.coroutines.Job? = null
    @Volatile var session = AppDownloads.SILENT
}

/** Shows Android's install confirmation when the installer asks for it. */
class UpdateStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            AppDownloads.outcomes.value = AppDownloads.Outcome(
                intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1),
                status == PackageInstaller.STATUS_SUCCESS,
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
            )
            return
        }
        run {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(confirm) }
        }
    }
}
