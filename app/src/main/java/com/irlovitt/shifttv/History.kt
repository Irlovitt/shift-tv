package com.irlovitt.shifttv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the viewer left off (for Home's Continue row) and what's new in their libraries (for
 * Recently added). Kept on the TV only.
 */
object History {
    /** One thing to pick up again. [data] holds what's needed to resume it. */
    data class Item(val key: String, val kind: String, val title: String, val subtitle: String, val art: String?, val time: Long, val data: JSONObject)

    private fun prefs(c: Context) = c.getSharedPreferences("shifttv_history", Context.MODE_PRIVATE)

    private fun load(c: Context, name: String): MutableList<Item> = runCatching {
        val arr = JSONArray(prefs(c).getString(name, "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            Item(it.getString("key"), it.getString("kind"), it.getString("title"), it.optString("subtitle"), it.optString("art").ifBlank { null }, it.getLong("time"), it.optJSONObject("data") ?: JSONObject())
        }.toMutableList()
    }.getOrDefault(mutableListOf())

    private fun save(c: Context, name: String, list: List<Item>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("key", it.key).put("kind", it.kind).put("title", it.title).put("subtitle", it.subtitle).put("art", it.art.orEmpty()).put("time", it.time).put("data", it.data)) }
        prefs(c).edit().putString(name, arr.toString()).apply()
    }

    // Continue watching / playing / listening: each profile has its own.
    fun continueItems(c: Context): List<Item> = load(c, ProfileData.key(c, "continue")).sortedByDescending { it.time }

    fun record(c: Context, key: String, kind: String, title: String, subtitle: String, art: String?, data: JSONObject) {
        val name = ProfileData.key(c, "continue")
        val list = load(c, name).filter { it.key != key }.toMutableList()
        list.add(0, Item(key, kind, title, subtitle, art, System.currentTimeMillis(), data))
        save(c, name, list.sortedByDescending { it.time }.take(20))
    }

    fun forget(c: Context, key: String) = ProfileData.key(c, "continue").let { name -> save(c, name, load(c, name).filter { it.key != key }) }

    /** Empties the active profile's Continue row. */
    fun clearContinue(c: Context) = save(c, ProfileData.key(c, "continue"), emptyList())

    // Recently added: items first seen after Shift started tracking.
    fun recentlyAdded(c: Context): List<Item> =
        load(c, "added").filter { System.currentTimeMillis() - it.time < 14L * 86_400_000L }.sortedByDescending { it.time }

    /**
     * Compares a library's items with what was seen before. New ones join Recently added; the
     * very first look only remembers everything, so nothing floods in on day one.
     */
    fun noteLibrary(c: Context, library: String, items: List<Item>) {
        val p = prefs(c)
        val seenKey = "seen_$library"
        val seen = p.getStringSet(seenKey, null)
        val keys = items.map { it.key }.toSet()
        if (seen != null) {
            val fresh = items.filter { it.key !in seen }
            if (fresh.isNotEmpty()) {
                val list = load(c, "added").filter { a -> fresh.none { it.key == a.key } }.toMutableList()
                fresh.forEach { list.add(0, it.copy(time = System.currentTimeMillis())) }
                save(c, "added", list.take(60))
            }
        }
        p.edit().putStringSet(seenKey, (seen.orEmpty() + keys)).apply()
    }
}
