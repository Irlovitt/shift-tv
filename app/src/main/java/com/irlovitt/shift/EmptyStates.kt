@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shift

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One choice in an empty section's "+ Add" menu. With [download], Shift downloads and installs
 * the app itself when it isn't installed yet ([packageName] tells it whether it is).
 */
data class AddOption(
    val label: String,
    val detail: String,
    val packageName: String? = null,
    val download: (() -> String)? = null,
    val action: (Context) -> Unit,
)

/** An empty section that says what goes here, how to add it, and offers a "+ Add" button. */
@Composable
fun EmptySection(
    title: String,
    body: String,
    steps: List<String>,
    addLabel: String,
    options: List<AddOption>,
) {
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }
    var installing by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    fun choose(option: AddOption) {
        val pkg = option.packageName
        val download = option.download
        if (download == null || (pkg != null && InstalledApps.launch(context, pkg))) {
            option.action(context)
            return
        }
        installing = option.label
        progress = 0
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val apk = AppDownloads.download(context, download(), "download.apk") { p -> scope.launch { progress = p } }
                    AppDownloads.install(context, apk, pkg)
                }.isSuccess
            }
            installing = null
            if (!ok) info = "Couldn't download ${option.label}. Check the internet connection and try again."
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .width(760.dp)
                .background(PanelColor, RoundedCornerShape(18.dp))
                .padding(32.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall, color = Color.White)
            Text(body, color = QuietText, style = MaterialTheme.typography.bodyLarge)
            steps.forEachIndexed { i, step ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("${i + 1}.", color = QuietText)
                    Text(step, color = Color.White)
                }
            }
            Row {
                DialogButton("+  $addLabel", Modifier.width(280.dp)) { menuOpen = true }
            }
        }
    }

    if (menuOpen) {
        ShiftDialog(title = addLabel, onDismiss = { menuOpen = false }, width = 560.dp) { first ->
            options.forEachIndexed { i, option ->
                Column {
                    DialogButton(option.label, Modifier.focusRequesterIf(first, i == 0)) {
                        menuOpen = false
                        choose(option)
                    }
                    Text(option.detail, color = QuietText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 8.dp, top = 4.dp))
                }
            }
            DialogButton("Cancel") { menuOpen = false }
        }
    }
    installing?.let { name ->
        ShiftDialog(title = "Installing $name", onDismiss = {}) { first ->
            Text(
                if (progress < 100) "Downloading\u2026 $progress%" else "Starting the install\u2026 Confirm Install on the next screen.",
                color = Color.White,
            )
            Box(modifier = Modifier.focusRequesterIf(first, false))
        }
    }
    info?.let { message ->
        ShiftDialog(title = addLabel, onDismiss = { info = null }) { first ->
            Text(message, color = Color.White)
            DialogButton("OK", Modifier.focusRequesterIf(first, true)) { info = null }
        }
    }
}

/** Opens an app if installed, otherwise searches for it in the Amazon Appstore. */
/** Opens an app if installed, otherwise its Amazon Appstore page (one press on Get). */
fun openOrFind(context: Context, packageName: String, appstoreQuery: String) {
    if (!InstalledApps.launch(context, packageName)) AppDownloads.openAppstorePage(context, packageName, appstoreQuery)
}

fun openAppstoreSearch(context: Context, query: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("amzn://apps/android?s=" + Uri.encode(query)))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/** Opens an app's own screen, trying its TV entry point first. */
fun openPackage(context: Context, vararg packages: String): Boolean = packages.any { InstalledApps.launch(context, it) }

@Composable
fun MoviesEmpty(kind: String) = EmptySection(
    title = "No $kind yet",
    body = "${kind.replaceFirstChar { it.uppercase() }} come from your own media server (Plex, Jellyfin or Emby). Connecting a server inside Shift is coming in a future update; until then, add the server's app and sign in there.",
    steps = listOf(
        "Choose + Add a server and pick Plex, Jellyfin or Emby.",
        "Sign in to your server in that app.",
        "When Shift's server connection arrives, your $kind will fill this tab automatically.",
    ),
    addLabel = "Add a server",
    options = listOf(
        AddOption("Plex", "Opens Plex, or its Appstore page to install.") { openOrFind(it, "com.plexapp.android", "Plex") },
        AddOption("Jellyfin", "Opens Jellyfin, or its Appstore page to install.") { openOrFind(it, "org.jellyfin.androidtv", "Jellyfin") },
        AddOption("Emby", "Opens Emby, or its Appstore page to install.") { openOrFind(it, "tv.emby.embyatv", "Emby") },
    ),
)

@Composable
fun MusicEmpty() = EmptySection(
    title = "No music yet",
    body = "Music comes from the music libraries on your Plex, Jellyfin or Emby server, with music apps like TIDAL one press away. Server music rows are coming in a future update.",
    steps = listOf(
        "Choose + Add music to open or install a music app.",
        "For your own music, add it to a Plex, Jellyfin or Emby music library.",
    ),
    addLabel = "Add music",
    options = listOf(
        AddOption("TIDAL", "Opens TIDAL, or its Appstore page to install.") { openOrFind(it, "com.aspiro.tidal", "TIDAL") },
        AddOption("Plexamp or Plex", "Your server's music library.") { openOrFind(it, "com.plexapp.android", "Plex") },
        AddOption("Spotify", "Opens Spotify, or its Appstore page to install.") { openOrFind(it, "com.spotify.tv.android", "Spotify") },
    ),
)

@Composable
fun LiveTvEmpty() = EmptySection(
    title = "Set up Live TV",
    body = "Shift's own guide (antenna and free streaming channels in one list) is coming in a future update. You can watch antenna channels today through the TV's built-in tuner.",
    steps = listOf(
        "Connect your antenna to the TV's ANT/Cable input.",
        "Choose + Add channels, then Scan antenna channels. It takes a few minutes.",
        "Choose Watch antenna channels to open the TV's guide.",
    ),
    addLabel = "Add channels",
    options = listOf(
        AddOption("Scan antenna channels", "Runs the TV's channel scan for over-the-air stations.") {
            openPackage(it, "com.amazon.tv.channelscan", "com.amazon.tv.livetv")
        },
        AddOption("Watch antenna channels", "Opens the TV's Live TV guide.") {
            if (!openPackage(it, "com.amazon.tv.livetv")) openAppstoreSearch(it, "Live TV")
        },
        AddOption("Free streaming channels", "Pluto TV, Tubi and Plex free channels; opens or installs the app.") {
            openOrFind(it, "tv.pluto.android", "Pluto TV")
        },
    ),
)

@Composable
fun GamesEmpty() = EmptySection(
    title = "No games yet",
    body = "Games come from a USB stick (played with RetroArch), Android games you install, and cloud gaming. Shift's game library scanner is coming in a future update.",
    steps = listOf(
        "Choose + Add games, then RetroArch. Shift downloads and installs it for you.",
        "Put your games on a USB stick in one folder per console, for example /nes, /snes, /ps1.",
        "Pair a Bluetooth controller in Fire TV Settings → Remotes & Bluetooth Devices.",
    ),
    addLabel = "Add games",
    options = listOf(
        AddOption(
            "RetroArch (emulator)",
            "Plays games from your USB stick. Shift downloads the official build and installs it.",
            packageName = "com.retroarch",
            download = { AppDownloads.retroArchUrl() },
        ) { InstalledApps.launch(it, "com.retroarch") },
        AddOption("Amazon Luna (cloud)", "Cloud games, some included with Prime. Opens it in the Appstore.") { openAppstoreSearch(it, "Amazon Luna") },
        AddOption("Browse Appstore games", "Android games that work with a controller.") { openAppstoreSearch(it, "games") },
    ),
)
