package com.irlovitt.shifttv

import android.content.Context

/** A media server Shift can browse and play from: Plex, Jellyfin or Emby. Calls run off the main thread. */
interface MediaServer {
    val id: String
    val label: String
    fun serverName(c: Context): String?
    fun isConnected(c: Context): Boolean
    fun disconnect(c: Context)
    fun sections(c: Context): List<PlexSection>
    fun onDeck(c: Context): List<PlexItem>
    fun recentlyAdded(c: Context, sectionKey: String): List<PlexItem>
    fun all(c: Context, sectionKey: String): List<PlexItem>
    fun children(c: Context, ratingKey: String): List<PlexItem>
    fun metadata(c: Context, ratingKey: String): PlexItem?
    fun image(c: Context, path: String?, w: Int = 300, h: Int = 450): String?
    fun directUrl(c: Context, item: PlexItem): String?
    fun transcodeUrl(c: Context, item: PlexItem): String?
    fun reportProgress(c: Context, ratingKey: String, positionMs: Long, durationMs: Long, state: String)
    fun markWatched(c: Context, ratingKey: String)
    fun subtitleUrl(c: Context, key: String): String?
}

object Servers {
    val jellyfin = Jellyfin("jellyfin", "Jellyfin")
    val emby = Jellyfin("emby", "Emby")
    val all: List<MediaServer> get() = listOf(Plex, jellyfin, emby, Subsonic)
    fun of(id: String?): MediaServer = all.firstOrNull { it.id == id } ?: Plex
    fun connected(c: Context) = all.filter { it.isConnected(c) }
}
