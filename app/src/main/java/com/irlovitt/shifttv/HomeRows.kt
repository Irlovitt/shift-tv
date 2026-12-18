@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Home's Continue row: what this profile left off, so each profile sees only its own. */
@Composable
fun ContinueRow(row: RowConfig, profileId: String, refreshKey: Int) {
    val context = LocalContext.current
    val cont by produceState(initialValue = emptyList<History.Item>(), refreshKey, profileId) {
        value = withContext(Dispatchers.IO) { History.continueItems(context).take(15) }
    }
    val shown = if (row.maxTiles > 0) cont.take(row.maxTiles) else cont
    if (shown.isNotEmpty()) MediaRow(row.displayTitle(), shown)
}

/** Home's Recently added row: new in your libraries. */
@Composable
fun RecentRow(row: RowConfig, refreshKey: Int) {
    val context = LocalContext.current
    val added by produceState(initialValue = emptyList<History.Item>(), refreshKey) {
        value = withContext(Dispatchers.IO) {
            runCatching { scanLibraries(context) }
            History.recentlyAdded(context).take(20)
        }
    }
    val shown = if (row.maxTiles > 0) added.take(row.maxTiles) else added
    if (shown.isNotEmpty()) MediaRow(row.displayTitle(), shown)
}

@Composable
private fun MediaRow(title: String, items: List<History.Item>) {
    val context = LocalContext.current
    Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(start = 14.dp, end = 40.dp, top = 14.dp, bottom = 14.dp)) {
        items(items, key = { title + it.key }) { item -> MediaTile(item) { resume(context, item) } }
    }
    Spacer(Modifier.height(8.dp))
}

private fun kindLabel(kind: String) = when (kind) {
    "game" -> "Game"; "movie" -> "Movie"; "tv" -> "Live TV"; "antenna" -> "Antenna"; "radio" -> "Radio"; "album" -> "Music"; else -> ""
}

@Composable
private fun MediaTile(item: History.Item, onClick: () -> Unit) {
    val context = LocalContext.current
    val art by produceState<ImageBitmap?>(null, item.key) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                when {
                    item.art != null -> FreeTv.logo(context, item.art)
                    item.kind == "game" -> Console.entries.firstOrNull { it.name == item.data.optString("console") }?.let {
                        GameMeta.boxArt(context, Game(item.data.optString("title"), item.data.optString("path"), it), 300)
                    }
                    else -> null
                }
            }.getOrNull()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.width(200.dp)) {
        Surface(
            border = focusRing(RoundedCornerShape(10.dp)),
            glow = focusGlow(),
            onClick = onClick,
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
            colors = ClickableSurfaceDefaults.colors(containerColor = PanelColor, focusedContainerColor = PanelColor),
            modifier = Modifier.size(width = 200.dp, height = 112.dp),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                val a = art
                if (a != null) Image(a, item.title, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(6.dp))
                else Text(item.title, color = Color.White, textAlign = TextAlign.Center, maxLines = 3, modifier = Modifier.padding(10.dp))
                Text(
                    kindLabel(item.kind), color = Accent, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                )
            }
        }
        Text(item.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
        Text(item.subtitle, color = QuietText, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
    }
}

/** Picks the item up again in the right player. */
private fun resume(context: Context, item: History.Item) {
    val d = item.data
    runCatching {
        when (item.kind) {
            "game" -> Console.entries.firstOrNull { it.name == d.optString("console") }?.let {
                val g = Game(d.optString("title"), d.optString("path"), it)
                if (CustomEmulators.get(context, it) != null) CustomEmulators.launch(context, g) else GameActivity.start(context, g)
            }
            "movie" -> VideoPlayerActivity.start(context, d.optString("uri"), title = d.optString("title"), art = item.art)
            "tv" -> {
                val ch = TvChannel(d.optLong("id"), "", d.optString("number"), d.optString("name"), null, null, d.optString("source"),
                    stream = d.optString("stream"), logoUrl = d.optString("logo").ifBlank { null })
                StreamPlayerActivity.lineup = listOf(ch)
                StreamPlayerActivity.start(context, ch)
            }
            "antenna" -> LiveTvActivity.start(context, TvChannel(d.optLong("id"), d.optString("input"), "", d.optString("name"), null, null, LiveTv.FIRE_TV))
            "radio" -> {
                val s = Station(d.optString("id"), d.optString("name"), d.optString("stream"), d.optString("logo").ifBlank { null },
                    d.optString("detail"), d.optString("source"), d.optString("fallback").ifBlank { null })
                RadioPlayerActivity.start(context, listOf(s), s)
            }
            "album" -> {
                val arr = d.optJSONArray("tracks") ?: return@runCatching
                val tracks = (0 until arr.length()).map { arr.getJSONObject(it) }.map { Track(it.optString("t"), it.optString("u"), it.optString("a")) }
                if (tracks.isNotEmpty()) MusicPlayerActivity.start(context, tracks)
            }
        }
    }
}

/** Looks through movies, games and albums for anything new since last time. Call off the main thread. */
private fun scanLibraries(context: Context) {
    val prefs = context.getSharedPreferences("shifttv", Context.MODE_PRIVATE)
    val shares = MusicFiles.shares(context)
    if (prefs.getBoolean("movies_setup_done", false)) {
        val movies = (if (prefs.getBoolean("movies_local", true)) Movies.local(context) else emptyList()) + shares.flatMap { Movies.fromShare(context, it) }
        History.noteLibrary(context, "movies", movies.map {
            History.Item("movie:" + it.file.uri, "movie", it.name, it.year?.let { y -> "Added · $y" } ?: "Added", null, 0,
                JSONObject().put("uri", it.file.uri).put("title", it.name))
        })
    }
    if (GameLibrary.hasAnyAccess(context)) {
        History.noteLibrary(context, "games", GameLibrary.scan(context).map {
            History.Item("game:" + it.path, "game", GameLibrary.cleanTitle(it.title), it.console.label, null, 0,
                JSONObject().put("path", it.path).put("console", it.console.name).put("title", it.title))
        })
    }
    if (prefs.getBoolean("music_setup_done", false)) {
        val albums = (if (prefs.getBoolean("music_local", true)) MusicFiles.local(context) else emptyMap()) +
            shares.map { MusicFiles.shareTracks(context, it) }.fold(emptyMap()) { a, b -> a + b }
        History.noteLibrary(context, "albums", albums.map { (name, tracks) ->
            History.Item("album:$name" + tracks.firstOrNull()?.uri, "album", name, "${tracks.size} songs", null, 0,
                JSONObject().put("tracks", org.json.JSONArray().apply { tracks.take(300).forEach { put(JSONObject().put("t", it.title).put("u", it.uri).put("a", it.album)) } }))
        })
    }
}
