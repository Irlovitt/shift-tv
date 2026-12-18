package com.irlovitt.shifttv

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.limelight.binding.audio.AndroidAudioRenderer
import com.limelight.binding.video.CrashListener
import com.limelight.binding.video.MediaCodecDecoderRenderer
import com.limelight.binding.video.PerfOverlayListener
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.NvConnectionListener
import com.limelight.nvstream.StreamConfiguration
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.input.ControllerPacket
import com.limelight.nvstream.jni.MoonBridge
import com.limelight.preferences.PreferenceConfiguration
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * Streams a game from a paired PC inside Shift. Back opens Shift's menu (resume, disconnect,
 * or quit the game on the PC). Controllers are passed through; the Fire TV remote works as a basic pad.
 */
class StreamActivity : ComponentActivity(), NvConnectionListener, SurfaceHolder.Callback {
    private lateinit var host: PcHost
    private lateinit var app: PcApp
    private var conn: NvConnection? = null
    private var decoder: MediaCodecDecoderRenderer? = null
    private var started = false
    private var menuOpen = false

    /** Button and stick state per controller, sent to the PC as one packet on every change. */
    private class Pad {
        var buttons = 0
        var lt: Byte = 0
        var rt: Byte = 0
        var lx: Short = 0
        var ly: Short = 0
        var rx: Short = 0
        var ry: Short = 0
    }
    private val pads = HashMap<Int, Pad>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NowPlaying.pauseForVideo()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val address = intent.getStringExtra(EXTRA_ADDRESS)
        host = PcStream.hosts(this).firstOrNull { it.address == address } ?: run { finish(); return }
        app = PcApp(host, intent.getIntExtra(EXTRA_APP_ID, 0), intent.getStringExtra(EXTRA_APP_NAME).orEmpty(), intent.getBooleanExtra(EXTRA_HDR, false))

        val prefs = PreferenceConfiguration().apply {
            val mode = windowManager.defaultDisplay.mode
            // Match the TV's resolution up to 4K, at 60 frames per second.
            width = if (mode.physicalWidth >= 3840) 3840 else 1920
            height = if (mode.physicalWidth >= 3840) 2160 else 1080
            fps = 60
            bitrate = if (width >= 3840) 50_000 else 20_000
        }
        val metered = (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
        val dec = MediaCodecDecoderRenderer(
            this, prefs,
            CrashListener { },
            0, metered, false, "",
            PerfOverlayListener { },
        )
        decoder = dec
        var formats = MoonBridge.VIDEO_FORMAT_H264
        if (dec.isHevcSupported) formats = formats or MoonBridge.VIDEO_FORMAT_H265
        if (dec.isAv1Supported) formats = formats or MoonBridge.VIDEO_FORMAT_AV1_MAIN8

        val config = StreamConfiguration.Builder()
            .setResolution(prefs.width, prefs.height)
            .setLaunchRefreshRate(prefs.fps)
            .setRefreshRate(prefs.fps)
            .setApp(PcStream.nvApp(app))
            .setBitrate(prefs.bitrate)
            .setEnableSops(true)
            .enableLocalAudioPlayback(false)
            .setMaxPacketSize(1392)
            .setRemoteConfiguration(StreamConfiguration.STREAM_CFG_AUTO)
            .setSupportedVideoFormats(formats)
            .setAttachedGamepadMask(1)
            .setClientRefreshRateX100((windowManager.defaultDisplay.refreshRate * 100).roundToInt())
            .setAudioConfiguration(MoonBridge.AUDIO_CONFIGURATION_STEREO)
            .setColorSpace(dec.preferredColorSpace)
            .setColorRange(dec.preferredColorRange)
            .setPersistGamepadsAfterDisconnect(true)
            .build()

        conn = NvConnection(
            applicationContext,
            ComputerDetails.AddressTuple(host.address, NvHTTP.DEFAULT_HTTP_PORT),
            host.httpsPort, PcStream.UNIQUE_ID, config, PcStream.crypto(this), host.cert,
        )

        val surface = SurfaceView(this).apply { holder.addCallback(this@StreamActivity) }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(surface, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        })
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        Toast.makeText(this, "Connecting to ${host.name}… Press Back for the menu.", Toast.LENGTH_LONG).show()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (started) return
        started = true
        decoder?.setRenderTarget(holder)
        conn?.start(AndroidAudioRenderer(this, false), decoder, this)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopStream()
    }

    override fun onStop() {
        super.onStop()
        stopStream()
        if (!isFinishing) finish()
    }

    private fun stopStream() {
        val c = conn ?: return
        conn = null
        thread { runCatching { c.stop() } }
    }

    private fun toastAndFinish(text: String) = runOnUiThread {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        finish()
    }

    // NvConnectionListener
    override fun stageStarting(stage: String) {}
    override fun stageComplete(stage: String) {}
    override fun stageFailed(stage: String, portFlags: Int, errorCode: Int) =
        toastAndFinish("Couldn't connect to ${host.name} ($stage). Check that Sunshine is running and the PC is awake.")
    override fun connectionStarted() {}
    override fun connectionTerminated(errorCode: Int) =
        toastAndFinish(if (errorCode == 0) "Stream ended." else "The stream stopped (error $errorCode).")
    override fun connectionStatusUpdate(connectionStatus: Int) {
        if (connectionStatus == MoonBridge.CONN_STATUS_POOR) runOnUiThread {
            Toast.makeText(this, "Weak connection to the PC. A wired connection helps.", Toast.LENGTH_SHORT).show()
        }
    }
    override fun displayMessage(message: String) = runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    override fun displayTransientMessage(message: String) = displayMessage(message)
    override fun rumble(controllerNumber: Short, lowFreqMotor: Short, highFreqMotor: Short) {}
    override fun rumbleTriggers(controllerNumber: Short, leftTrigger: Short, rightTrigger: Short) {}
    override fun setHdrMode(enabled: Boolean, hdrMetadata: ByteArray?) {}
    override fun setMotionEventState(controllerNumber: Short, motionType: Byte, reportRateHz: Short) {}
    override fun setControllerLED(controllerNumber: Short, r: Byte, g: Byte, b: Byte) {}

    private fun openMenu() {
        if (menuOpen) return
        menuOpen = true
        AlertDialog.Builder(this)
            .setTitle(app.name)
            .setItems(arrayOf("Resume", "Disconnect (the game keeps running on the PC)", "Quit the game on the PC")) { _, which ->
                when (which) {
                    1 -> finish()
                    2 -> thread { PcStream.quit(this, host); runOnUiThread { finish() } }
                }
            }
            .setOnDismissListener { menuOpen = false }
            .show()
    }

    private fun send(port: Int) {
        val p = pads.getOrPut(port) { Pad() }
        val mask = pads.keys.fold(0) { acc, n -> acc or (1 shl n) }.toShort()
        conn?.sendControllerInput(port.toShort(), mask, p.buttons, p.lt, p.rt, p.lx, p.ly, p.rx, p.ry)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (menuOpen) return super.dispatchKeyEvent(event)
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) openMenu()
            return true
        }
        val device = event.device
        val gamepad = device != null && device.controllerNumber > 0 &&
            (device.sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
                device.sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK)
        val port = if (gamepad) (device!!.controllerNumber - 1).coerceIn(0, 3) else 0
        val flag = if (gamepad) gamepadFlag(code) else remoteFlag(code)
        val pad = pads.getOrPut(port) { Pad() }
        val down = event.action == KeyEvent.ACTION_DOWN
        when {
            flag != null -> pad.buttons = if (down) pad.buttons or flag else pad.buttons and flag.inv()
            gamepad && code == KeyEvent.KEYCODE_BUTTON_L2 -> pad.lt = if (down) 0xFF.toByte() else 0
            gamepad && code == KeyEvent.KEYCODE_BUTTON_R2 -> pad.rt = if (down) 0xFF.toByte() else 0
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.repeatCount == 0) send(port)
        return true
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.source and InputDevice.SOURCE_JOYSTICK != InputDevice.SOURCE_JOYSTICK) return super.dispatchGenericMotionEvent(event)
        val port = ((event.device?.controllerNumber ?: 1) - 1).coerceIn(0, 3)
        val pad = pads.getOrPut(port) { Pad() }
        fun stick(v: Float) = (v * 32767).roundToInt().coerceIn(-32768, 32767).toShort()
        fun trig(v: Float) = (v * 255).roundToInt().coerceIn(0, 255).toByte()
        pad.lx = stick(event.getAxisValue(MotionEvent.AXIS_X))
        pad.ly = stick(-event.getAxisValue(MotionEvent.AXIS_Y))
        pad.rx = stick(event.getAxisValue(MotionEvent.AXIS_Z))
        pad.ry = stick(-event.getAxisValue(MotionEvent.AXIS_RZ))
        pad.lt = trig(maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE)))
        pad.rt = trig(maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS)))
        // The d-pad on many controllers arrives as a hat axis.
        val hx = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hy = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val dpad = ControllerPacket.LEFT_FLAG or ControllerPacket.RIGHT_FLAG or ControllerPacket.UP_FLAG or ControllerPacket.DOWN_FLAG
        if (hx != 0f || hy != 0f || pad.buttons and dpad != 0) {
            var b = pad.buttons and dpad.inv()
            if (hx < -0.5f) b = b or ControllerPacket.LEFT_FLAG
            if (hx > 0.5f) b = b or ControllerPacket.RIGHT_FLAG
            if (hy < -0.5f) b = b or ControllerPacket.UP_FLAG
            if (hy > 0.5f) b = b or ControllerPacket.DOWN_FLAG
            pad.buttons = b
        }
        send(port)
        return true
    }

    companion object {
        const val EXTRA_ADDRESS = "address"
        const val EXTRA_APP_ID = "app_id"
        const val EXTRA_APP_NAME = "app_name"
        const val EXTRA_HDR = "hdr"

        fun start(context: Context, app: PcApp) {
            context.startActivity(
                Intent(context, StreamActivity::class.java)
                    .putExtra(EXTRA_ADDRESS, app.host.address)
                    .putExtra(EXTRA_APP_ID, app.id)
                    .putExtra(EXTRA_APP_NAME, app.name)
                    .putExtra(EXTRA_HDR, app.hdr)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }

        private fun gamepadFlag(code: Int): Int? = when (code) {
            KeyEvent.KEYCODE_BUTTON_A -> ControllerPacket.A_FLAG
            KeyEvent.KEYCODE_BUTTON_B -> ControllerPacket.B_FLAG
            KeyEvent.KEYCODE_BUTTON_X -> ControllerPacket.X_FLAG
            KeyEvent.KEYCODE_BUTTON_Y -> ControllerPacket.Y_FLAG
            KeyEvent.KEYCODE_DPAD_UP -> ControllerPacket.UP_FLAG
            KeyEvent.KEYCODE_DPAD_DOWN -> ControllerPacket.DOWN_FLAG
            KeyEvent.KEYCODE_DPAD_LEFT -> ControllerPacket.LEFT_FLAG
            KeyEvent.KEYCODE_DPAD_RIGHT -> ControllerPacket.RIGHT_FLAG
            KeyEvent.KEYCODE_BUTTON_L1 -> ControllerPacket.LB_FLAG
            KeyEvent.KEYCODE_BUTTON_R1 -> ControllerPacket.RB_FLAG
            KeyEvent.KEYCODE_BUTTON_START -> ControllerPacket.PLAY_FLAG
            KeyEvent.KEYCODE_BUTTON_SELECT -> ControllerPacket.BACK_FLAG
            KeyEvent.KEYCODE_BUTTON_THUMBL -> ControllerPacket.LS_CLK_FLAG
            KeyEvent.KEYCODE_BUTTON_THUMBR -> ControllerPacket.RS_CLK_FLAG
            KeyEvent.KEYCODE_BUTTON_MODE -> ControllerPacket.SPECIAL_BUTTON_FLAG
            else -> null
        }

        /** The Fire TV remote as a basic pad: arrows, OK = A, Rewind = B, Play/Pause = Start, Menu = Guide. */
        private fun remoteFlag(code: Int): Int? = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> ControllerPacket.UP_FLAG
            KeyEvent.KEYCODE_DPAD_DOWN -> ControllerPacket.DOWN_FLAG
            KeyEvent.KEYCODE_DPAD_LEFT -> ControllerPacket.LEFT_FLAG
            KeyEvent.KEYCODE_DPAD_RIGHT -> ControllerPacket.RIGHT_FLAG
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> ControllerPacket.A_FLAG
            KeyEvent.KEYCODE_MEDIA_REWIND -> ControllerPacket.B_FLAG
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> ControllerPacket.PLAY_FLAG
            KeyEvent.KEYCODE_MENU -> ControllerPacket.SPECIAL_BUTTON_FLAG
            else -> null
        }
    }
}
