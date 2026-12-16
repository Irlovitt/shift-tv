package com.irlovitt.shift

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
    private lateinit var player: ExoPlayer
    private var index by mutableIntStateOf(0)
    private var nowPlaying by mutableStateOf<String?>(null)
    private var problem by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (lineup.isEmpty()) { finish(); return }
        index = lineup.indexOfFirst { it.id == intent.getStringExtra(EXTRA_ID) }.coerceAtLeast(0)
        player = freeTvPlayer(this)
        player.addListener(object : Player.Listener {
            override fun onMediaMetadataChanged(m: MediaMetadata) {
                // Stations send "Artist - Title" as the stream title.
                nowPlaying = (m.title ?: m.station)?.toString()?.takeIf { it.isNotBlank() }
            }
            override fun onPlayerError(error: PlaybackException) {
                problem = "This station isn't playing right now. Press Up or Down for another."
            }
        })
        play()

        setContent {
            MaterialTheme {
                val s = lineup[index]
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
                                ?: Text("♫", style = MaterialTheme.typography.displayLarge, color = Accent)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.width(520.dp)) {
                            Text(s.source.uppercase(), color = Accent, style = MaterialTheme.typography.labelLarge)
                            Text(s.name, color = Color.White, style = MaterialTheme.typography.displaySmall)
                            Text(nowPlaying ?: s.detail, color = Color(0xFFD5DEE8), style = MaterialTheme.typography.titleMedium)
                            problem?.let { Text(it, color = Color(0xFFE5A54B)) }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                DialogButton(if (fav) "★ Favorite" else "☆ Add to favorites", Modifier.width(240.dp).focusRequesterIf(first, true)) {
                                    Radio.toggleFavorite(this@RadioPlayerActivity, s); fav = !fav
                                }
                                DialogButton("Stop", Modifier.width(140.dp)) { finish() }
                            }
                            Text("Up / Down: next station  ·  Back: stop", color = QuietText, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
            }
        }
    }

    private fun play() {
        problem = null
        nowPlaying = null
        player.setMediaItem(androidx.media3.common.MediaItem.fromUri(lineup[index].stream))
        player.prepare()
        player.playWhenReady = true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { index = (index + 1) % lineup.size; play(); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { index = (index - 1 + lineup.size) % lineup.size; play(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { player.playWhenReady = !player.playWhenReady; return true }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::player.isInitialized) player.release()
    }

    companion object {
        private const val EXTRA_ID = "id"
        var lineup: List<Station> = emptyList()

        fun start(context: Context, row: List<Station>, station: Station) {
            lineup = row
            context.startActivity(Intent(context, RadioPlayerActivity::class.java).putExtra(EXTRA_ID, station.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
