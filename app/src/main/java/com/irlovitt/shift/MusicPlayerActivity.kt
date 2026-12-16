package com.irlovitt.shift

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

/** Plays a folder of songs in order: Left/Right skip, OK or Play/Pause pauses, Back stops. */
class MusicPlayerActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private var index by mutableIntStateOf(0)
    private var title by mutableStateOf("")
    private var artist by mutableStateOf<String?>(null)
    private var playing by mutableStateOf(true)
    private var problem by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val q = queue
        if (q.isEmpty()) { finish(); return }
        player = musicPlayer(this)
        player.setMediaItems(q.map { MediaItem.Builder().setUri(it.uri).setMediaId(it.uri).build() }, intent.getIntExtra(EXTRA_START, 0), 0)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                index = player.currentMediaItemIndex; title = q[index].title; artist = null; problem = null
            }
            override fun onMediaMetadataChanged(m: MediaMetadata) {
                m.title?.toString()?.takeIf { it.isNotBlank() }?.let { title = it }
                artist = listOfNotNull(m.artist, m.albumTitle).joinToString(" · ").ifBlank { null }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlayerError(error: PlaybackException) {
                problem = "Couldn't play this file (${error.errorCodeName}). Skipping."
                if (player.hasNextMediaItem()) { player.seekToNextMediaItem(); player.prepare() }
            }
        })
        index = intent.getIntExtra(EXTRA_START, 0); title = q[index].title
        player.prepare(); player.playWhenReady = true

        setContent {
            MaterialTheme {
                val first = remember { FocusRequester() }
                Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF141B24), Color(0xFF2A1D5C)))), contentAlignment = Alignment.Center) {
                    Row(horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(240.dp).background(Color(0x33000000), RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
                            Text("♫", style = MaterialTheme.typography.displayLarge, color = Accent)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.width(560.dp)) {
                            Text(q[index].album.uppercase(), color = Accent, style = MaterialTheme.typography.labelLarge)
                            Text(title, color = Color.White, style = MaterialTheme.typography.displaySmall)
                            artist?.let { Text(it, color = Color(0xFFD5DEE8), style = MaterialTheme.typography.titleMedium) }
                            Text("Song ${index + 1} of ${q.size}", color = QuietText)
                            problem?.let { Text(it, color = Color(0xFFE5A54B)) }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                DialogButton("⏮", Modifier.width(90.dp)) { player.seekToPreviousMediaItem() }
                                DialogButton(if (playing) "Pause" else "Play", Modifier.width(150.dp).focusRequesterIf(first, true)) { player.playWhenReady = !player.playWhenReady }
                                DialogButton("⏭", Modifier.width(90.dp)) { player.seekToNextMediaItem() }
                                DialogButton("Stop", Modifier.width(120.dp)) { finish() }
                            }
                        }
                    }
                }
                LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { player.playWhenReady = !player.playWhenReady; return true }
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { player.seekToNextMediaItem(); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND -> { player.seekToPreviousMediaItem(); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::player.isInitialized) player.release()
    }

    companion object {
        private const val EXTRA_START = "start"
        var queue: List<Track> = emptyList()

        fun start(context: Context, tracks: List<Track>, startAt: Int = 0) {
            queue = tracks
            context.startActivity(Intent(context, MusicPlayerActivity::class.java).putExtra(EXTRA_START, startAt).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
