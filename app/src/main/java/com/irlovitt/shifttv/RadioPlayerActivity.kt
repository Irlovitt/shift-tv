package com.irlovitt.shifttv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Now playing: plays a station with its logo, the song title (when the station sends it), and
 * Up/Down to change station within the row it came from.
 */
class RadioPlayerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!intent.getBooleanExtra("resume", false)) {
            val row = pendingLineup
            val at = row.indexOfFirst { it.id == intent.getStringExtra(EXTRA_ID) }.coerceAtLeast(0)
            if (row.isEmpty()) { finish(); return }
            NowPlaying.playStation(this, row, at)
        }
        setContent {
            MaterialTheme {
                val s = NowPlaying.stations.getOrNull(NowPlaying.index) ?: run { finish(); return@MaterialTheme }
                var fav by remember(s.id) { mutableStateOf(Radio.isFavorite(this, s.id)) }
                val logo by produceState<ImageBitmap?>(null, s.id) {
                    value = withContext(Dispatchers.IO) { s.logo?.let { FreeTv.logo(this@RadioPlayerActivity, it) } }
                }
                val first = remember { FocusRequester() }
                Box(
                    Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF141B24), Color(0xFF1D345C)))),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(260.dp).background(Color(0x33000000), RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
                            logo?.let { Image(it, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(20.dp)) }
                                ?: Text("\u266B", style = MaterialTheme.typography.displayLarge, color = Accent)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.width(520.dp)) {
                            Text(s.source.uppercase(), color = Accent, style = MaterialTheme.typography.labelLarge)
                            Text(s.name, color = Color.White, style = MaterialTheme.typography.displaySmall)
                            Text(NowPlaying.subtitle ?: s.detail, color = Color(0xFFD5DEE8), style = MaterialTheme.typography.titleMedium)
                            NowPlaying.status?.let { Text(it, color = Color(0xFFE5A54B), style = MaterialTheme.typography.titleSmall) }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                DialogButton(if (NowPlaying.isPlaying || NowPlaying.status != null) "Pause" else "Play", Modifier.width(140.dp).focusRequesterIf(first, true)) { NowPlaying.toggle() }
                                DialogButton(if (fav) "\u2605 Favorite" else "\u2606 Favorite", Modifier.width(200.dp)) {
                                    Radio.toggleFavorite(this@RadioPlayerActivity, s); fav = !fav
                                }
                                DialogButton("Stop", Modifier.width(120.dp)) { NowPlaying.stop(this@RadioPlayerActivity); finish() }
                            }
                            Text("Up / Down: next station  \u00b7  Back: keep listening in Shift TV", color = QuietText, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { NowPlaying.stepStation(this, 1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { NowPlaying.stepStation(this, -1); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { NowPlaying.toggle(); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        private const val EXTRA_ID = "id"
        private var pendingLineup: List<Station> = emptyList()

        fun start(context: Context, row: List<Station>, station: Station) {
            pendingLineup = row
            context.startActivity(Intent(context, RadioPlayerActivity::class.java).putExtra(EXTRA_ID, station.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
