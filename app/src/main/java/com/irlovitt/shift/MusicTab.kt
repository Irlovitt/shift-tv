@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shift

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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

/** The Music tab: live music like Live TV. Favorites, SomaFM, popular stations, then genres. */
@Composable
fun MusicTab(refreshKey: Int) {
    val context = LocalContext.current
    val favorites by produceState(initialValue = emptyList<Station>(), refreshKey) {
        value = withContext(Dispatchers.IO) { Radio.favorites(context) }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(bottom = 48.dp), modifier = Modifier.fillMaxSize()) {
        item(key = "intro") {
            Text(
                "Live music from free radio. Press a station to listen; Up and Down change station. Your own music server comes next.",
                color = QuietText, style = MaterialTheme.typography.labelMedium,
            )
        }
        if (favorites.isNotEmpty()) item(key = "fav") { StationRow("Your favorites", favorites, first = true) }
        item(key = "soma") { LoadedRow("SomaFM · ad-free, listener supported", first = favorites.isEmpty()) { Radio.soma(context) } }
        item(key = "top") { LoadedRow("Popular stations") { Radio.stations(context, null) } }
        Radio.genres.forEach { (label, tag) ->
            item(key = "g_$tag") { LoadedRow(label) { Radio.stations(context, tag) } }
        }
    }
}

@Composable
private fun LoadedRow(title: String, first: Boolean = false, load: () -> List<Station>) {
    val stations by produceState<List<Station>?>(initialValue = null, title) {
        value = withContext(Dispatchers.IO) { runCatching(load).getOrDefault(emptyList()) }
    }
    val list = stations
    when {
        list == null -> Column {
            if (!first) Divider()
            Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
            Text("Loading…", color = QuietText)
        }
        list.isEmpty() -> {}
        else -> StationRow(title, list, first)
    }
}

@Composable
private fun Divider() = Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp).height(1.dp).background(Color(0x33FFFFFF)))

@Composable
private fun StationRow(title: String, stations: List<Station>, first: Boolean = false) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!first) Divider()
        Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(end = 40.dp)) {
            items(stations, key = { it.id }) { s -> StationTile(s) { RadioPlayerActivity.start(context, stations, s) } }
        }
    }
}

@Composable
private fun StationTile(station: Station, onClick: () -> Unit) {
    val context = LocalContext.current
    val logo by produceState<ImageBitmap?>(initialValue = null, station.id) {
        value = withContext(Dispatchers.IO) { station.logo?.let { FreeTv.logo(context, it) } }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.width(140.dp)) {
        Surface(
            onClick = onClick,
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
            colors = ClickableSurfaceDefaults.colors(containerColor = PanelColor, focusedContainerColor = PanelColor),
            modifier = Modifier.size(140.dp),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                val l = logo
                if (l != null) Image(l, station.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(12.dp))
                else Text(station.name, color = Color.White, textAlign = TextAlign.Center, maxLines = 3, modifier = Modifier.padding(10.dp))
            }
        }
        Text(station.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
    }
}
