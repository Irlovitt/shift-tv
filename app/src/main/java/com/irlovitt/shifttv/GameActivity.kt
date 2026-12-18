package com.irlovitt.shifttv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.ShaderConfig
import com.swordfish.libretrodroid.Variable
import com.swordfish.libretrodroid.VirtualFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

/**
 * Plays a game inside Shift. Downloads the console's core the first time, then runs it with
 * LibretroDroid. Back (or a controller's Home button, or Select + Start) opens Shift's pause menu.
 */
class GameActivity : ComponentActivity() {
    private var retroView: GLRetroView? = null
    private lateinit var game: Game
    private var snapshot: ByteArray? = null
    private var pendingAction: String? = null
    private var padMap: Map<Int, Int> = emptyMap()
    private var selectHeld = false
    private var startHeld = false

    private var status by mutableStateOf("Starting…")

    private val menu = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) pendingAction = result.data?.getStringExtra(PauseMenuActivity.EXTRA_ACTION)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NowPlaying.pauseForVideo()
        applicationContext.let { app -> Thread { runCatching { EmulatorSettings.freeMemory(app) } }.start() }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val path = intent.getStringExtra(EXTRA_PATH)
        val console = intent.getStringExtra(EXTRA_CONSOLE)?.let { runCatching { Console.valueOf(it) }.getOrNull() }
        if (path == null || console == null) { finish(); return }
        game = Game(intent.getStringExtra(EXTRA_TITLE) ?: File(path).nameWithoutExtension, path, console)

        setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(GameLibrary.cleanTitle(game.title), style = MaterialTheme.typography.headlineMedium, color = Color.White)
                        Text(status, color = QuietText, modifier = Modifier.width(560.dp))
                    }
                }
            }
        }

        lifecycleScope.launch {
            val prepared = withContext(Dispatchers.IO) {
                runCatching {
                    val core = Cores.ensure(this@GameActivity, console) { p ->
                        lifecycleScope.launch { status = "Getting the ${console.label} emulator (first time only)… $p%" }
                    }
                    lifecycleScope.launch { status = "Loading…" }
                    core to prepareRom(path, console)
                }
            }
            prepared.onSuccess { (core, rom) -> startGame(core, rom) }
                .onFailure { fail("Couldn't start this game: ${it.message ?: "unknown error"}. Check the internet connection for the first play of each console.") }
        }
    }

    /** Either a file path, or a list of files opened from a drive picked in the folder picker. */
    private sealed class Rom {
        class Path(val path: String) : Rom()
        class Virtual(val files: List<VirtualFile>) : Rom()
    }

    private fun prepareRom(path: String, console: Console): Rom {
        val isZip = path.endsWith(".zip", true) || (path.startsWith("content://") && Docs.name(Uri.parse(path)).endsWith(".zip", true))
        if (path.startsWith("content://")) {
            val uri = Uri.parse(path)
            if (isZip && console != Console.Arcade) {
                val copy = File(cacheDir, "download.zip")
                contentResolver.openInputStream(uri)!!.use { i -> copy.outputStream().use { i.copyTo(it) } }
                return Rom.Path(unzip(copy.absolutePath))
            }
            val name = Docs.name(uri)
            val files = mutableListOf(VirtualFile("/vfs/$name", contentResolver.openFileDescriptor(uri, "r")!!))
            // Disc images: the .cue/.m3u points at other files in the same folder.
            if (name.substringAfterLast('.').lowercase() in setOf("cue", "m3u", "gdi", "ccd")) {
                Docs.siblings(this, uri).forEach { (n, u) ->
                    runCatching { contentResolver.openFileDescriptor(u, "r") }.getOrNull()?.let { files += VirtualFile("/vfs/$n", it) }
                }
            }
            return Rom.Virtual(files)
        }
        return Rom.Path(if (isZip && console != Console.Arcade) unzip(path) else path)
    }

    /** Most cores can't open .zip files themselves; unpack the game into the cache first. */
    private fun unzip(path: String): String {
        val out = File(cacheDir, "rom").apply { deleteRecursively(); mkdirs() }
        ZipFile(path).use { zip ->
            val entry = zip.entries().asSequence().filter { !it.isDirectory }.maxByOrNull { it.size } ?: error("Empty zip")
            val dest = File(out, File(entry.name).name)
            zip.getInputStream(entry).use { i -> dest.outputStream().use { i.copyTo(it) } }
            return dest.absolutePath
        }
    }

    private fun saveDir(kind: String) = File(filesDir, "$kind/${game.console.name}").apply { mkdirs() }
    private fun sramFile() = File(saveDir("saves"), safeName() + ".srm")
    private fun stateFile() = File(saveDir("states"), safeName() + ".state")
    private fun safeName() = game.title.replace(Regex("[^A-Za-z0-9 ._()-]"), "_")

    private fun startGame(core: File, rom: Rom) {
        History.record(this, "game:" + game.path, "game", GameLibrary.cleanTitle(game.title), game.console.label, null,
            org.json.JSONObject().put("path", game.path).put("console", game.console.name).put("title", game.title))
        val data = GLRetroViewData(this).apply {
            coreFilePath = core.absolutePath
            when (rom) {
                is Rom.Path -> gameFilePath = rom.path
                is Rom.Virtual -> gameVirtualFiles = rom.files
            }
            systemDirectory = File(filesDir, "system").apply { mkdirs() }.absolutePath
            savesDirectory = saveDir("saves").absolutePath
            variables = EmulatorSettings.variables(this@GameActivity, game.console).map { Variable(it.key, it.value) }.toTypedArray()
            saveRAMState = sramFile().takeIf { it.exists() }?.readBytes()
            shader = ShaderConfig.Sharp
            rumbleEventsEnabled = false
        }
        val view = GLRetroView(this, data).apply { isFocusable = false }
        lifecycle.addObserver(view)
        retroView = view
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(AndroidColor.BLACK)
            addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        })
        hideSystemBars()
        lifecycleScope.launch {
            view.getGLRetroErrors().collect { code ->
                fail(
                    when (code) {
                        GLRetroView.ERROR_LOAD_LIBRARY -> "The ${game.console.label} emulator didn't load on this TV."
                        GLRetroView.ERROR_LOAD_GAME -> "This game file couldn't be opened. It may be damaged or for a different console."
                        GLRetroView.ERROR_GL_NOT_COMPATIBLE -> "This TV's graphics chip can't run the ${game.console.label} emulator."
                        else -> "The game stopped unexpectedly."
                    },
                )
            }
        }
        Toast.makeText(this, "Press Back for the menu", Toast.LENGTH_LONG).show()
    }

    private fun fail(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    override fun onResume() {
        super.onResume()
        if (::game.isInitialized) padMap = ControllerMap.custom(this, game.console)
        val view = retroView ?: return
        val action = pendingAction ?: return
        pendingAction = null
        // Run once the emulator is running again; these calls go through its own thread.
        view.post {
            when (action) {
                PauseMenuActivity.ACTION_SAVE -> snapshot?.let { stateFile().writeBytes(it); toast("Saved") }
                PauseMenuActivity.ACTION_LOAD -> stateFile().takeIf { it.exists() }?.let { if (view.unserializeState(it.readBytes())) toast("Loaded") }
                PauseMenuActivity.ACTION_RESTART -> view.reset()
                PauseMenuActivity.ACTION_QUIT -> finish()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // Emulation is paused by now, so the save RAM can be read directly.
        retroView?.let { view -> runCatching { sramFile().writeBytes(view.serializeSRAM(false)) } }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun openMenu() {
        val view = retroView ?: return
        snapshot = runCatching { view.serializeState() }.getOrNull()
        menu.launch(
            Intent(this, PauseMenuActivity::class.java)
                .putExtra(PauseMenuActivity.EXTRA_TITLE, GameLibrary.cleanTitle(game.title))
                .putExtra(PauseMenuActivity.EXTRA_HAS_STATE, stateFile().exists())
                .putExtra(PauseMenuActivity.EXTRA_CONSOLE, game.console.name),
        )
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val view = retroView ?: return super.dispatchKeyEvent(event)
        val down = event.action == KeyEvent.ACTION_DOWN
        val code = event.keyCode

        // Menu: Back, a controller's Home button, or Select + Start together.
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_MODE) {
            if (!down && event.repeatCount == 0) openMenu()
            return true
        }
        if (code == KeyEvent.KEYCODE_BUTTON_SELECT) selectHeld = down
        if (code == KeyEvent.KEYCODE_BUTTON_START) startHeld = down
        if (selectHeld && startHeld) {
            selectHeld = false; startHeld = false
            view.sendKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_SELECT, 0)
            view.sendKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_START, 0)
            openMenu()
            return true
        }
        if (event.repeatCount > 0) return true

        val device = event.device
        val gamepad = device != null && device.controllerNumber > 0 &&
            (device.sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
                device.sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK)
        val action = if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP

        if (gamepad && code in GAMEPAD_KEYS) {
            val retro = if (code in ControllerMap.physicalButtons) ControllerMap.retroFor(padMap, code) else code
            view.sendKeyEvent(action, retro, device!!.controllerNumber - 1)
            return true
        }
        // The Fire TV remote plays as player 1: OK = A, Rewind = B, Play/Pause = Start, Menu = Select.
        remoteToRetro(code)?.let { view.sendKeyEvent(action, it, 0); return true }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val view = retroView ?: return super.dispatchGenericMotionEvent(event)
        val port = (event.device?.controllerNumber ?: 0) - 1
        if (port >= 0 && event.source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK) {
            view.sendMotionEvent(GLRetroView.MOTION_SOURCE_DPAD, event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_HAT_Y), port)
            view.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_Y), port)
            view.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, event.getAxisValue(MotionEvent.AXIS_Z), event.getAxisValue(MotionEvent.AXIS_RZ), port)
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_CONSOLE = "console"
        const val EXTRA_TITLE = "title"

        fun start(context: Context, game: Game) {
            context.startActivity(
                Intent(context, GameActivity::class.java)
                    .putExtra(EXTRA_PATH, game.path)
                    .putExtra(EXTRA_CONSOLE, game.console.name)
                    .putExtra(EXTRA_TITLE, game.title)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }

        private val GAMEPAD_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START,
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR,
        )

        /** Android names the bottom button A; the emulator calls it B (like a Super Nintendo pad). */
        private fun gamepadToRetro(code: Int) = when (code) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A
            KeyEvent.KEYCODE_BUTTON_X -> KeyEvent.KEYCODE_BUTTON_Y
            KeyEvent.KEYCODE_BUTTON_Y -> KeyEvent.KEYCODE_BUTTON_X
            else -> code
        }

        private fun remoteToRetro(code: Int): Int? = when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> code
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> KeyEvent.KEYCODE_BUTTON_A
            KeyEvent.KEYCODE_MEDIA_REWIND -> KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> KeyEvent.KEYCODE_BUTTON_Y
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> KeyEvent.KEYCODE_BUTTON_START
            KeyEvent.KEYCODE_MENU -> KeyEvent.KEYCODE_BUTTON_SELECT
            else -> null
        }
    }
}
