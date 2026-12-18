package com.irlovitt.shifttv

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

/** An app the launcher can show and open. */
data class TvApp(
    val packageName: String,
    val label: String,
    /** Wide TV banner when the app has one, otherwise its icon. */
    val art: ImageBitmap?,
    val hasBanner: Boolean,
)

object InstalledApps {

    /** Lists launchable apps, TV apps first, without Shift itself. Call off the main thread. */
    fun load(context: Context): List<TvApp> {
        val pm = context.packageManager
        val tvApps = query(pm, Intent.CATEGORY_LEANBACK_LAUNCHER)
        val phoneApps = query(pm, Intent.CATEGORY_LAUNCHER)

        val seen = HashSet<String>()
        val result = ArrayList<TvApp>()
        for (info in tvApps + phoneApps) {
            val pkg = info.activityInfo.packageName
            if (pkg == context.packageName || !seen.add(pkg)) continue
            result += toTvApp(pm, info)
        }
        return result.sortedWith(compareByDescending<TvApp> { it.hasBanner }.thenBy { it.label.lowercase() })
    }

    /** Opens an app, preferring its TV entry point. */
    fun launch(context: Context, packageName: String): Boolean {
        val pm = context.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(packageName)
            ?: pm.getLaunchIntentForPackage(packageName)
            ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    /** Opens Fire OS's own home screen (or any other installed home app). */
    fun openOtherHome(context: Context): Boolean {
        val pm = context.packageManager
        val home = query(pm, Intent.CATEGORY_HOME)
            .map { it.activityInfo }
            .filter { it.packageName != context.packageName }
            .sortedByDescending { it.packageName.startsWith("com.amazon") }
            .firstOrNull() ?: return false
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .setClassName(home.packageName, home.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Let Fire TV's home stay this once instead of being replaced by Shift TV again.
        HomeWatcher.allowAmazonHome = true
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    private fun query(pm: PackageManager, category: String): List<ResolveInfo> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
        return runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
    }

    private fun toTvApp(pm: PackageManager, info: ResolveInfo): TvApp {
        val activity = info.activityInfo
        val banner = runCatching { activity.loadBanner(pm) }.getOrNull()
            ?: runCatching { activity.applicationInfo.loadBanner(pm) }.getOrNull()
        val drawable = banner ?: runCatching { activity.loadIcon(pm) }.getOrNull()
        val art = drawable?.let { d ->
            val w = if (banner != null) 320 else 160
            val h = if (banner != null) 180 else 160
            runCatching { d.toBitmap(w, h).asImageBitmap() }.getOrNull()
        }
        return TvApp(
            packageName = activity.packageName,
            label = info.loadLabel(pm).toString(),
            art = art,
            hasBanner = banner != null,
        )
    }
}
