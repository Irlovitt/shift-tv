@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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

/**
 * TV shows from your own files. Names like "The.Office.S02E05.Halloween.mkv", "Show 2x05" or
 * "Show/Season 2/05 - Title.mkv" become show → season → episode.
 */
object Shows {
    // Name reading is shared with Shift for Linux.
    fun isEpisode(name: String) = MediaNames.isEpisode(name)
    fun parse(t: Track): Episode? = MediaNames.episode(t)
    private fun group(eps: List<Episode>): List<LocalShow> = MediaNames.shows(eps)

    /** Shows on USB drives and the TV's "TV Shows" folder. Call off the main thread. */
    fun local(context: Context): List<LocalShow> = group(
        (MusicFiles.local(context, MusicFiles.videoExtensions, "TV Shows").values.flatten() +
            MusicFiles.local(context, MusicFiles.videoExtensions, "Movies").values.flatten()).mapNotNull(::parse),
    )

    fun fromShare(context: Context, s: MusicShare): List<LocalShow> =
        group(MusicFiles.shareTracks(context, s, extensions = MusicFiles.videoExtensions, tag = "video").values.flatten().mapNotNull(::parse))

    // Watched episodes, so "Next up" knows where you are. Each profile has its own.
    private fun watchedPrefs(c: Context) = c.getSharedPreferences("shifttv_watched", Context.MODE_PRIVATE)
    fun isWatched(c: Context, uri: String) = watchedPrefs(c).getBoolean(ProfileData.key(c, uri), false)
    fun setWatched(c: Context, uri: String, on: Boolean) = watchedPrefs(c).edit().putBoolean(ProfileData.key(c, uri), on).apply()

    /** The episode to play next: one in progress, else the first unwatched after the last watched. */
    fun nextUp(c: Context, show: LocalShow): Episode? {
        show.episodes.firstOrNull { Movies.resumeAt(c, it.file.uri) > 0 }?.let { return it }
        val last = show.episodes.indexOfLast { isWatched(c, it.file.uri) }
        return show.episodes.drop(last + 1).firstOrNull { !isWatched(c, it.file.uri) } ?: if (last < 0) show.episodes.firstOrNull() else null
    }

    fun label(e: Episode) = MediaNames.episodeLabel(e)
}

/** Rows of your own shows, one per source. */
@Composable
fun LocalShowRows(title: String, key: Int, load: () -> List<LocalShow>) {
    var open by remember { mutableStateOf<LocalShow?>(null) }
    val shows by produceState<List<LocalShow>?>(null, title, key) { value = withContext(Dispatchers.IO) { runCatching(load).getOrDefault(emptyList()) } }
    val list = shows ?: return
    if (list.isEmpty()) return
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // Next up across these shows.
        val next = remember(list, key) { list.mapNotNull { s -> Shows.nextUp(context, s)?.takeIf { e -> Movies.resumeAt(context, e.file.uri) > 0 || s.episodes.any { Shows.isWatched(context, it.file.uri) } }?.let { s to it } } }
        if (next.isNotEmpty()) {
            RowTitle("Next up · $title")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 40.dp)) {
                items(next, key = { it.second.file.uri }) { (s, e) -> ShowTile(s, Shows.label(e)) { playEpisode(context, e) } }
            }
        }
        RowTitle("$title · ${list.size} shows")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 40.dp)) {
            items(list, key = { it.name }) { s -> ShowTile(s, "${s.seasons.size} season${if (s.seasons.size == 1) "" else "s"} · ${s.episodes.size} episodes") { open = s } }
        }
    }
    open?.let { s -> LocalShowPage(s) { open = null } }
}

@Composable
private fun RowTitle(t: String) {
    Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp).height(1.dp).background(Color(0x33FFFFFF)))
    Text(t, style = MaterialTheme.typography.titleMedium, color = Color.White)
}

fun playEpisode(context: Context, e: Episode, fromStart: Boolean = false) =
    VideoPlayerActivity.start(context, e.file.uri, fromStart = fromStart, title = "${e.show}: ${Shows.label(e)}")

private fun showInfo(context: Context, s: LocalShow) = Movies.info(context, Movie(Track(s.name, "show:" + s.name, ""), s.name, null), kind = "television series")

@Composable
private fun ShowTile(s: LocalShow, sub: String, onClick: () -> Unit) {
    val context = LocalContext.current
    val poster by produceState<ImageBitmap?>(null, s.name) {
        value = withContext(Dispatchers.IO) { runCatching { showInfo(context, s).posterUrl?.let { FreeTv.logo(context, it) } }.getOrNull() }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.width(130.dp)) {
        Surface(
            border = focusRing(RoundedCornerShape(8.dp)),
            glow = focusGlow(),
            onClick = onClick,
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
            colors = ClickableSurfaceDefaults.colors(containerColor = PanelColor, focusedContainerColor = PanelColor),
            modifier = Modifier.size(width = 130.dp, height = 195.dp),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                val p = poster
                if (p != null) Image(p, s.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Text(s.name, color = Color.White, textAlign = TextAlign.Center, maxLines = 5, modifier = Modifier.padding(10.dp))
            }
        }
        Text(s.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
        Text(sub, color = QuietText, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
    }
}

/** A show's page: description, Next up, and every season's episodes. */
@Composable
private fun LocalShowPage(s: LocalShow, onClose: () -> Unit) {
    val context = LocalContext.current
    var version by remember { mutableStateOf(0) }
    val info by produceState<MovieInfo?>(null, s.name) { value = withContext(Dispatchers.IO) { runCatching { showInfo(context, s) }.getOrNull() } }
    val next = remember(version) { Shows.nextUp(context, s) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(horizontal = 64.dp, vertical = 40.dp),
            modifier = Modifier.fillMaxSize().background(Color(0xF7101418)),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(s.name, style = MaterialTheme.typography.displaySmall, color = Color.White)
                        Text(info?.description ?: "", color = QuietText, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    DialogButton("Back", Modifier.width(140.dp)) { onClose() }
                }
            }
            next?.let { e ->
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val resume = Movies.resumeAt(context, e.file.uri)
                        DialogButton((if (resume > 0) "Resume " else "Play ") + Shows.label(e), Modifier.width(420.dp)) { onClose(); playEpisode(context, e) }
                    }
                }
            }
            s.seasons.forEach { (season, eps) ->
                item(key = "season$season") {
                    Text(if (season == 0) "Specials" else "Season $season", style = MaterialTheme.typography.titleMedium, color = Accent, modifier = Modifier.padding(top = 10.dp))
                }
                items(eps, key = { it.file.uri }) { e ->
                    val watched = Shows.isWatched(context, e.file.uri)
                    val resume = Movies.resumeAt(context, e.file.uri)
                    DialogButton(
                        "E${e.number}  ${e.title ?: e.file.title}" + when { resume > 0 -> "  ·  ${resume / 60_000} min in"; watched -> "  ·  Watched ✓"; else -> "" },
                    ) { onClose(); playEpisode(context, e) }
                }
            }
        }
    }
}
