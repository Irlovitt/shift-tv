package com.irlovitt.shifttv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * A person's profile. [icon] is an emoji (blank shows the first letter); [locked] needs the
 * parental PIN to switch to; [kids] needs the PIN for settings and home-screen changes.
 */
data class Profile(val id: String, val name: String, val color: Int, val icon: String = "", val locked: Boolean = false, val kids: Boolean = false)

data class Folder(val id: String, val name: String, val packages: List<String>)

/** One profile's home screen layout: tile order, hidden apps and folders. */
data class Arrangement(
    val order: List<String> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val folders: List<Folder> = emptyList(),
)

/** Saves profiles and layouts on the TV only. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("shifttv", Context.MODE_PRIVATE)

    fun loadProfiles(): List<Profile> {
        val raw = prefs.getString(KEY_PROFILES, null) ?: return listOf(DEFAULT_PROFILE)
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Profile(o.getString("id"), o.getString("name"), o.getInt("color"), o.optString("icon"), o.optBoolean("locked"), o.optBoolean("kids"))
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: listOf(DEFAULT_PROFILE)
    }

    fun saveProfiles(profiles: List<Profile>) {
        val arr = JSONArray()
        profiles.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("color", it.color).put("icon", it.icon).put("locked", it.locked).put("kids", it.kids)) }
        prefs.edit().putString(KEY_PROFILES, arr.toString()).apply()
    }

    fun activeProfileId(profiles: List<Profile>): String {
        val saved = prefs.getString(KEY_ACTIVE, null)
        return profiles.firstOrNull { it.id == saved }?.id ?: profiles.first().id
    }

    // The household's parental PIN, stored only as a salted, slow hash.
    fun pinHash(): String? = prefs.getString("parent_pin", null)
    fun setPinHash(v: String?) = prefs.edit().apply { if (v == null) remove("parent_pin") else putString("parent_pin", v) }.apply()

    fun setActiveProfileId(id: String) = prefs.edit().putString(KEY_ACTIVE, id).apply()

    fun pickerOnWake(): Boolean = prefs.getBoolean(KEY_PICKER, true)

    fun setPickerOnWake(value: Boolean) = prefs.edit().putBoolean(KEY_PICKER, value).apply()

    fun loadArrangement(profileId: String): Arrangement {
        val raw = prefs.getString(KEY_ARRANGEMENT + profileId, null) ?: return Arrangement()
        return runCatching {
            val o = JSONObject(raw)
            val order = o.optJSONArray("order").toStrings()
            val hidden = o.optJSONArray("hidden").toStrings().toSet()
            val foldersArr = o.optJSONArray("folders") ?: JSONArray()
            val folders = List(foldersArr.length()) { i ->
                val f = foldersArr.getJSONObject(i)
                Folder(f.getString("id"), f.getString("name"), f.optJSONArray("packages").toStrings())
            }
            Arrangement(order, hidden, folders)
        }.getOrDefault(Arrangement())
    }

    fun saveArrangement(profileId: String, a: Arrangement) {
        val folders = JSONArray()
        a.folders.forEach { f ->
            folders.put(JSONObject().put("id", f.id).put("name", f.name).put("packages", JSONArray(f.packages)))
        }
        val o = JSONObject()
            .put("order", JSONArray(a.order))
            .put("hidden", JSONArray(a.hidden.toList()))
            .put("folders", folders)
        prefs.edit().putString(KEY_ARRANGEMENT + profileId, o.toString()).apply()
    }

    fun removeArrangement(profileId: String) = prefs.edit().remove(KEY_ARRANGEMENT + profileId).apply()

    fun loadLayout(profileId: String): HomeLayout {
        val raw = prefs.getString(KEY_LAYOUT + profileId, null) ?: return HomeLayout()
        return runCatching {
            val o = JSONObject(raw)
            val rowsArr = o.optJSONArray("rows") ?: JSONArray()
            val rows = List(rowsArr.length()) { i ->
                val r = rowsArr.getJSONObject(i)
                RowConfig(
                    id = r.getString("id"),
                    visible = r.optBoolean("visible", true),
                    title = if (r.has("title")) r.getString("title") else null,
                    maxTiles = r.optInt("maxTiles", 0),
                )
            }
            HomeLayout(rows = rows, pinned = o.optJSONArray("pinned").toStrings(), bannerOn = o.optBoolean("bannerOn", true))
        }.getOrDefault(HomeLayout()).normalized()
    }

    fun saveLayout(profileId: String, layout: HomeLayout) {
        val rows = JSONArray()
        layout.rows.forEach { r ->
            val o = JSONObject().put("id", r.id).put("visible", r.visible).put("maxTiles", r.maxTiles)
            r.title?.let { o.put("title", it) }
            rows.put(o)
        }
        val o = JSONObject().put("rows", rows).put("pinned", JSONArray(layout.pinned)).put("bannerOn", layout.bannerOn)
        prefs.edit().putString(KEY_LAYOUT + profileId, o.toString()).apply()
    }

    fun removeLayout(profileId: String) = prefs.edit().remove(KEY_LAYOUT + profileId).apply()

    fun blockedApps(): Set<String> = prefs.getStringSet(KEY_BLOCKED, emptySet())?.toSet() ?: emptySet()

    fun setBlockedApps(packages: Set<String>) = prefs.edit().putStringSet(KEY_BLOCKED, packages).apply()

    fun screenMargin(): Int = prefs.getInt("screen_margin", 48)
    fun setScreenMargin(v: Int) = prefs.edit().putInt("screen_margin", v).apply()
    fun hiddenTabs(): Set<String> = prefs.getStringSet("hidden_tabs", emptySet()) ?: emptySet()
    fun setHiddenTabs(names: Set<String>) = prefs.edit().putStringSet("hidden_tabs", names).apply()

    fun navSounds(): Boolean = prefs.getBoolean(KEY_NAV_SOUNDS, true)

    fun setNavSounds(value: Boolean) = prefs.edit().putBoolean(KEY_NAV_SOUNDS, value).apply()

    fun statsOverlay(): Boolean = prefs.getBoolean(KEY_STATS_OVERLAY, false)

    fun setStatsOverlay(value: Boolean) = prefs.edit().putBoolean(KEY_STATS_OVERLAY, value).apply()

    private fun JSONArray?.toStrings(): List<String> =
        if (this == null) emptyList() else List(length()) { getString(it) }

    companion object {
        private const val KEY_PROFILES = "profiles"
        private const val KEY_ACTIVE = "active_profile"
        private const val KEY_PICKER = "picker_on_wake"
        private const val KEY_ARRANGEMENT = "arrangement_"
        private const val KEY_LAYOUT = "layout_"
        private const val KEY_STATS_OVERLAY = "stats_overlay"
        private const val KEY_BLOCKED = "blocked_apps"
        private const val KEY_NAV_SOUNDS = "nav_sounds"
        val DEFAULT_PROFILE = Profile(id = "default", name = "Me", color = 0)

        fun newId(): String = UUID.randomUUID().toString().take(8)
    }
}
