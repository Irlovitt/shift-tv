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

    // ------------------------------------------------------------------ other routes (Fire OS 14)
    // Fire OS 14 hides third-party accessibility helpers and switches them off. Two other routes:
    // making Shift TV the real home activity (an ADB command Amazon blocks on some models), or a
    // watcher that sees which app is in front through usage access and brings Shift TV back.

    /** What the last attempt to take over Home did, for the Home button page. */
    @Volatile var lastRoute: String = ""

    private fun homeIntent() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

    /** Shift TV is the TV's real home screen. */
    fun isRealHome(c: Context) =
        c.packageManager.resolveActivity(homeIntent(), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == c.packageName

    /** Asks Android to make Shift TV the home screen. Call off the main thread. */
    fun trySetRealHome(c: Context): Boolean {
        val out = SelfSetup.shell(c, "cmd package set-home-activity --user 0 ${c.packageName}/.MainActivity")?.firstOrNull().orEmpty().trim()
        SystemClock.sleep(500)
        val ok = isRealHome(c)
        lastRoute = "Home screen command: " + (out.lines().lastOrNull { it.isNotBlank() } ?: SelfSetup.lastShellError ?: "no reply").take(120) + if (ok) " (worked)" else " (didn't stick)"
        return ok
    }

    /** Gives Fire TV its own home back. Call off the main thread. */
    fun restoreAmazonHome(c: Context) {
        val amazon = c.packageManager.queryIntentActivities(homeIntent(), 0).firstOrNull { it.activityInfo.packageName == AMAZON_HOME }?.activityInfo ?: return
        SelfSetup.shell(c, "cmd package set-home-activity --user 0 ${amazon.packageName}/${amazon.name}")
    }

    fun watcherWanted(c: Context) = prefs(c).getBoolean("watcher", false)

    /** The watcher can see the front app and open Shift TV from the background. */
    fun watcherAllowed(c: Context): Boolean {
        val ops = c.getSystemService(android.app.AppOpsManager::class.java)
        val usage = runCatching { ops.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), c.packageName) == android.app.AppOpsManager.MODE_ALLOWED }.getOrDefault(false)
        return usage && Settings.canDrawOverlays(c)
    }

    /** Grants what the watcher needs (usage access, opening over other apps) and starts it. Call off the main thread. */
    fun startWatcher(c: Context): Boolean {
        SelfSetup.shell(c,
            "appops set ${c.packageName} GET_USAGE_STATS allow",
            "appops set ${c.packageName} SYSTEM_ALERT_WINDOW allow",
        )
        SystemClock.sleep(300)
        val ok = watcherAllowed(c)
        lastRoute += (if (lastRoute.isEmpty()) "" else "\n") + "Watcher: " + if (ok) "on" else "Fire TV didn't allow it (${SelfSetup.lastShellError ?: "usage access or opening over apps refused"})"
        if (!ok) return false
        prefs(c).edit().putBoolean("watcher", true).apply()
        HomeWatchService.start(c)
        return true
    }

    fun stopWatcher(c: Context) {
        prefs(c).edit().putBoolean("watcher", false).apply()
        runCatching { c.stopService(Intent(c, HomeWatchService::class.java)) }
    }

    /** Whether any route currently makes Home open Shift TV. */
    fun active(c: Context) = wanted(c) && (helperOn(c) || isRealHome(c) || (watcherWanted(c) && watcherAllowed(c)))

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
        onFront(this, pkg.toString(), event.className?.toString().orEmpty())
    }

    override fun onInterrupt() {}

    companion object {
        @Volatile private var lastLaunch = 0L

        /**
         * An app came to the front (from the accessibility helper or the watcher): when it's
         * Amazon's home, open Shift TV instead.
         */
        fun onFront(c: Context, pkg: String, cls: String) {
            val now = SystemClock.elapsedRealtime()
            val visit = visitStart > 0 && now - visitStart < 30 * 60_000
            if (!HomeTakeover.isAmazonHome(pkg)) {
                note("$pkg/$cls")
                // Anything else in front ends a "show Fire TV home" visit (except Shift's own brief flash).
                if (pkg != c.packageName) allowAmazonHome = false
                // Back in Shift TV: a visit to a Fire TV screen is over.
                else if (visit && now - visitStart > 2_000) visitStart = 0
                return
            }
            if (allowAmazonHome || !HomeTakeover.wanted(c)) { note("$pkg/$cls (allowed)"); return }
            if (visit) {
                // On a visit, leave Amazon's other screens alone; only its home screen is replaced.
                if (cls !in HomeTakeover.homeClasses(c)) { note("$pkg/$cls (left open: Shift TV opened it)"); return }
            } else if (cls.contains('.') && !cls.startsWith("android.")) {
                HomeTakeover.learnHomeClass(c, cls)
            }
            if (now - lastLaunch < 1_500) return
            lastLaunch = now
            note("$pkg/$cls (replaced with Shift TV)")
            runCatching {
                c.startActivity(
                    Intent(c, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                )
            }
        }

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


/**
 * The watcher: a small background service that checks which app is in front (usage access) a few
 * times a second, and opens Shift TV when Amazon's home comes up. Used where the accessibility
 * helper isn't allowed (Fire OS 14).
 */
class HomeWatchService : android.app.Service() {
    @Volatile private var running = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channel = "home"
        val nm = getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel(channel, "Home button", android.app.NotificationManager.IMPORTANCE_MIN))
        val n = android.app.Notification.Builder(this, channel).setSmallIcon(R.mipmap.ic_shifttv)
            .setContentTitle("Shift TV is your home screen").build()
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(7, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(7, n)
        }.onFailure { stopSelf(); return START_NOT_STICKY }
        if (!running) {
            running = true
            Thread { watch() }.apply { isDaemon = true }.start()
        }
        return START_STICKY
    }

    private fun watch() {
        val usm = getSystemService(android.app.usage.UsageStatsManager::class.java)
        var since = System.currentTimeMillis() - 2_000
        var front = ""
        while (running && HomeTakeover.watcherWanted(this)) {
            val now = System.currentTimeMillis()
            runCatching {
                val events = usm.queryEvents(since, now)
                val e = android.app.usage.UsageEvents.Event()
                while (events.hasNextEvent()) {
                    events.getNextEvent(e)
                    if (e.eventType == android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED) {
                        val key = "${e.packageName}/${e.className}"
                        if (key != front) { front = key; HomeWatcher.onFront(this, e.packageName, e.className.orEmpty()) }
                    }
                }
            }
            since = now
            SystemClock.sleep(400)
        }
        running = false
        stopSelf()
    }

    override fun onDestroy() { running = false; super.onDestroy() }

    companion object {
        fun start(c: Context) {
            runCatching { c.startForegroundService(Intent(c, HomeWatchService::class.java)) }
        }
    }
}

/** Starts the watcher after the TV restarts, if it's in use. */
class HomeWatchBootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (HomeTakeover.watcherWanted(context) && HomeTakeover.wanted(context)) HomeWatchService.start(context)
    }
}
