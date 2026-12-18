package com.irlovitt.shifttv

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Makes Shift the TV's home: when Fire TV's own home screen comes up (the Home button, startup,
 * leaving an app), Shift opens instead. Fire TV doesn't let you pick another launcher, so this uses
 * an accessibility helper that only looks at which app came to the front.
 */
object HomeTakeover {
    private const val AMAZON_HOME = "com.amazon.tv.launcher"
    private fun prefs(c: Context) = c.getSharedPreferences("shifttv_home", Context.MODE_PRIVATE)

    /** On, unless switched off in Shift. */
    fun wanted(c: Context) = prefs(c).getBoolean("on", true)
    fun setWanted(c: Context, on: Boolean) = prefs(c).edit().putBoolean("on", on).apply()

    private fun component(c: Context) = ComponentName(c, HomeWatcher::class.java).flattenToString()

    /** Whether the helper is switched on in the TV's settings. */
    fun helperOn(c: Context): Boolean =
        Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.split(':')?.any { it.equals(component(c), ignoreCase = true) } == true

    /** Turns the helper on or off through one-press setup's ADB. Call off the main thread. */
    fun setHelper(c: Context, on: Boolean): Boolean {
        val current = SelfSetup.shell(c, "settings get secure enabled_accessibility_services")?.firstOrNull()?.trim() ?: return false
        val list = current.split(':').filter { it.isNotBlank() && it != "null" && !it.equals(component(c), true) }
        val next = (if (on) list + component(c) else list).joinToString(":")
        SelfSetup.shell(c,
            if (next.isEmpty()) "settings delete secure enabled_accessibility_services" else "settings put secure enabled_accessibility_services $next",
            "settings put secure accessibility_enabled ${if (next.isEmpty()) 0 else 1}",
        ) ?: return false
        SystemClock.sleep(500)
        return helperOn(c) == on
    }

    /** Lets Fire TV's own home show once, for things only it does (profiles, Amazon's menus). */
    fun openFireTvHome(c: Context) {
        HomeWatcher.allowAmazonHome = true
        c.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(AMAZON_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    internal fun isAmazonHome(pkg: CharSequence?) = pkg?.toString() == AMAZON_HOME
}

class HomeWatcher : AccessibilityService() {
    private var lastLaunch = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName ?: return
        if (!HomeTakeover.isAmazonHome(pkg)) {
            // Anything else in front ends a "show Fire TV home" visit (except Shift's own brief flash).
            if (pkg.toString() != packageName) allowAmazonHome = false
            return
        }
        if (allowAmazonHome || !HomeTakeover.wanted(this)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastLaunch < 1_500) return
        lastLaunch = now
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            )
        }
    }

    override fun onInterrupt() {}

    companion object {
        @Volatile var allowAmazonHome = false
    }
}
