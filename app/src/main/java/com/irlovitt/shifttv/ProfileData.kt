package com.irlovitt.shifttv

import android.content.Context

/**
 * What each profile keeps to itself: Continue, resume points and watched marks. The original
 * profile ("default") keeps the keys Shift TV used before profiles had their own, so nothing is
 * lost on update; every other profile's keys start with "p_<id>:".
 */
object ProfileData {
    @Volatile private var cached: String? = null

    /** The profile using the TV now. */
    fun activeId(c: Context): String = cached ?: Store(c.applicationContext).let { s -> s.activeProfileId(s.loadProfiles()) }.also { cached = it }

    /** Called when the profile changes. */
    fun setActive(id: String) { cached = id }

    fun prefix(id: String): String = if (id == Store.DEFAULT_PROFILE.id) "" else "p_$id:"

    /** A key for the active profile. */
    fun key(c: Context, base: String): String = prefix(activeId(c)) + base

    private val FILES = listOf("shifttv_history", "shifttv_resume", "shifttv_watched")

    /** Forgets a removed profile's Continue, resume points and watched marks. */
    fun wipe(c: Context, id: String) {
        val p = prefix(id)
        FILES.forEach { name ->
            val prefs = c.getSharedPreferences(name, Context.MODE_PRIVATE)
            val doomed = prefs.all.keys.filter { k ->
                when {
                    p.isNotEmpty() -> k.startsWith(p)
                    // The original profile: its un-prefixed keys, but never the shared library lists.
                    name == "shifttv_history" -> k == "continue"
                    else -> !k.startsWith("p_")
                }
            }
            if (doomed.isNotEmpty()) prefs.edit().apply { doomed.forEach { remove(it) } }.apply()
        }
    }
}
