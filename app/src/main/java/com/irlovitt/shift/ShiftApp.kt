@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shift

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private val Accent = Color(0xFF4F8CFF)
private val Background = Color(0xFF101418)

private enum class Section(val title: String) {
    Home("Home"), Movies("Movies"), Shows("Shows"), LiveTv("Live TV"), Games("Games"), Apps("Apps")
}

@Composable
fun ShiftApp(refreshKey: Int) {
    val context = LocalContext.current
    val apps by produceState(initialValue = emptyList<TvApp>(), refreshKey) {
        value = withContext(Dispatchers.IO) { InstalledApps.load(context) }
    }
    var selected by rememberSaveable { mutableIntStateOf(0) }

    // As the home screen, Back never leaves Shift: it returns to the Home tab instead.
    BackHandler(enabled = true) { selected = Section.Home.ordinal }

    MaterialTheme(colorScheme = darkColorScheme(primary = Accent)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Background)
                .padding(horizontal = 48.dp, vertical = 24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                TabRow(selectedTabIndex = selected, modifier = Modifier.weight(1f)) {
                    Section.entries.forEachIndexed { index, section ->
                        Tab(
                            selected = index == selected,
                            onFocus = { selected = index },
                        ) {
                            Text(
                                text = section.title,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
                Clock()
            }
            Spacer(Modifier.height(24.dp))
            when (Section.entries[selected]) {
                Section.Home -> HomeSection(apps)
                Section.Apps -> AppGrid(apps)
                Section.Movies -> Placeholder("Movies from your Plex, Jellyfin and Emby servers will appear here.")
                Section.Shows -> Placeholder("Shows from your Plex, Jellyfin and Emby servers will appear here.")
                Section.LiveTv -> Placeholder("The Live TV guide will appear here.")
                Section.Games -> Placeholder("Your game library will appear here.")
            }
        }
    }
}

@Composable
private fun Clock() {
    val time by produceState(initialValue = now()) {
        while (true) {
            value = now()
            delay(15_000)
        }
    }
    Text(text = time, style = MaterialTheme.typography.titleLarge, color = Color.White)
}

private fun now(): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())

@Composable
private fun HomeSection(apps: List<TvApp>) {
    Column {
        Text("Your apps", style = MaterialTheme.typography.titleLarge, color = Color.White)
        Spacer(Modifier.height(12.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
        ) {
            items(apps.take(12), key = { it.packageName }) { app ->
                AppTile(app, Modifier.width(200.dp))
            }
        }
    }
}

@Composable
private fun AppGrid(apps: List<TvApp>) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(200.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
    ) {
        items(apps, key = { it.packageName }) { app -> AppTile(app) }
    }
}

@Composable
private fun AppTile(app: TvApp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(modifier = modifier) {
        Surface(
            onClick = { InstalledApps.launch(context, app.packageName) },
            shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(12.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize().background(Color(0xFF1E252D))) {
                val art = app.art
                if (art != null) {
                    Image(
                        bitmap = art,
                        contentDescription = app.label,
                        contentScale = if (app.hasBanner) ContentScale.Crop else ContentScale.Fit,
                        modifier = if (app.hasBanner) Modifier.fillMaxSize() else Modifier.fillMaxSize().padding(20.dp),
                    )
                } else {
                    Text(app.label, color = Color.White)
                }
            }
        }
        Text(
            text = app.label,
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFFB8C2CC),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp, start = 4.dp),
        )
    }
}

@Composable
private fun Placeholder(message: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(message, style = MaterialTheme.typography.titleMedium, color = Color(0xFFB8C2CC))
    }
}
