package com.irlovitt.shifttv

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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!intent.getBooleanExtra("resume", false)) {
            if (pending.isEmpty()) { finish(); return }
            NowPlaying.playTracks(this, pending, intent.getIntExtra(EXTRA_START, 0))
        }
        setContent {
            MaterialTheme {
                val q = NowPlaying.tracks
                val first = remember { FocusRequester() }
                Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF141B24), Color(0xFF2A1D5C)))), contentAlignment = Alignment.Center) {
                    Row(horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(240.dp).background(Color(0x33000000), RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
                            Text("\u266B", style = MaterialTheme.typography.displayLarge, color = Accent)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.width(560.dp)) {
                            Text(q.getOrNull(NowPlaying.index)?.album.orEmpty().uppercase(), color = Accent, style = MaterialTheme.typography.labelLarge)
                            Text(NowPlaying.title, color = Color.White, style = MaterialTheme.typography.displaySmall)
                            NowPlaying.subtitle?.let { Text(it, color = Color(0xFFD5DEE8), style = MaterialTheme.typography.titleMedium) }
                            Text("Song ${NowPlaying.index + 1} of ${q.size}", color = QuietText)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                DialogButton("\u23EE", Modifier.width(90.dp)) { NowPlaying.player(this@MusicPlayerActivity).seekToPreviousMediaItem() }
                                DialogButton(if (NowPlaying.isPlaying) "Pause" else "Play", Modifier.width(150.dp).focusRequesterIf(first, true)) { NowPlaying.toggle() }
                                DialogButton("\u23ED", Modifier.width(90.dp)) { NowPlaying.player(this@MusicPlayerActivity).seekToNextMediaItem() }
                                DialogButton("Stop", Modifier.width(120.dp)) { NowPlaying.stop(this@MusicPlayerActivity); finish() }
                            }
                            Text("Back: keep listening in Shift TV", color = QuietText, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val p = NowPlaying.player(this)
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { NowPlaying.toggle(); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { p.seekToNextMediaItem(); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND -> { p.seekToPreviousMediaItem(); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        private const val EXTRA_START = "start"
        private var pending: List<Track> = emptyList()

        fun start(context: Context, tracks: List<Track>, startAt: Int = 0) {
            pending = tracks
            context.startActivity(Intent(context, MusicPlayerActivity::class.java).putExtra(EXTRA_START, startAt).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
