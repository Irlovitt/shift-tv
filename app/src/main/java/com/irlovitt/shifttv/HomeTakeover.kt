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

    /**
     * Shift TV is opening one of Fire TV's own screens on purpose (the antenna scan, Live TV
     * settings). Some of those live inside Amazon's home app, so until Shift TV is back in front
     * (at most 30 minutes) only Amazon's actual home screen is replaced, not its other screens.
     */
    fun visiting(@Suppress("UNUSED_PARAMETER") c: Context) {
        HomeWatcher.visitStart = SystemClock.elapsedRealtime()
        HomeWatcher.note("Shift TV opened a Fire TV screen on purpose")
    }

    /** Amazon home-screen windows seen when Home was pressed, so a visit can tell them apart. */
    internal fun homeClasses(c: Context): Set<String> = prefs(c).getStringSet("home_classes", emptySet()) ?: emptySet()
    internal fun learnHomeClass(c: Context, cls: String) {
        val now = homeClasses(c)
        if (cls !in now) prefs(c).edit().putStringSet("home_classes", now + cls).apply()
    }
}

class HomeWatcher : AccessibilityService() {
    private var lastLaunch = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName ?: return
        val cls = event.className?.toString().orEmpty()
        val now = SystemClock.elapsedRealtime()
        val visit = visitStart > 0 && now - visitStart < 30 * 60_000
        if (!HomeTakeover.isAmazonHome(pkg)) {
            note("$pkg/$cls")
            // Anything else in front ends a "show Fire TV home" visit (except Shift's own brief flash).
            if (pkg.toString() != packageName) allowAmazonHome = false
            // Back in Shift TV: a visit to a Fire TV screen is over.
            else if (visit && now - visitStart > 2_000) visitStart = 0
            return
        }
        if (allowAmazonHome || !HomeTakeover.wanted(this)) { note("$pkg/$cls (allowed)"); return }
        if (visit) {
            // On a visit, leave Amazon's other screens alone; only its home screen is replaced.
            if (cls !in HomeTakeover.homeClasses(this)) { note("$pkg/$cls (left open: Shift TV opened it)"); return }
        } else if (cls.contains('.') && !cls.startsWith("android.")) {
            HomeTakeover.learnHomeClass(this, cls)
        }
        if (now - lastLaunch < 1_500) return
        lastLaunch = now
        note("$pkg/$cls (replaced with Shift TV)")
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
        @Volatile var visitStart = 0L

        /** The last screens that came to the front, for Advanced → Testing. Kept in memory only. */
        private val recent = ArrayDeque<String>()
        fun note(s: String) = synchronized(recent) {
            val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
            if (recent.lastOrNull()?.endsWith(s) != true) recent.addLast("$t  $s")
            while (recent.size > 15) recent.removeFirst()
        }
        fun recent(): List<String> = synchronized(recent) { recent.toList().reversed() }
    }
}
