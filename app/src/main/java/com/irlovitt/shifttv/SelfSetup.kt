package com.irlovitt.shifttv

import android.content.Context
import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import java.net.ConnectException

/**
 * One-press setup: Shift connects to the TV's own ADB debugging (the same thing a computer uses)
 * and grants itself the permissions Fire OS hides. The TV asks once to allow the connection.
 */
object SelfSetup {
    private fun commands(pkg: String) = listOf(
        "appops set $pkg MANAGE_EXTERNAL_STORAGE allow",
        "appops set $pkg GET_USAGE_STATS allow",
        "appops set $pkg REQUEST_INSTALL_PACKAGES allow",
        "pm grant $pkg android.permission.ACCESS_FINE_LOCATION",
        "pm grant $pkg android.permission.BLUETOOTH_CONNECT",
        "pm grant $pkg android.permission.BLUETOOTH_SCAN",
        "pm grant $pkg com.android.providers.tv.permission.READ_EPG_DATA",
    )

    sealed class Result {
        object Done : Result()
        object DebuggingOff : Result()
        class Failed(val reason: String) : Result()
    }

    private fun keyPair(context: Context): AdbKeyPair {
        val dir = File(context.filesDir, "adb").apply { mkdirs() }
        val priv = File(dir, "adbkey")
        val pub = File(dir, "adbkey.pub")
        if (!priv.exists() || !pub.exists()) AdbKeyPair.generate(priv, pub)
        return AdbKeyPair.read(priv, pub)
    }

    /** True once the viewer has allowed Shift's ADB connection (one-press setup done). */
    fun isSetUp(context: Context) = File(context.filesDir, "adb/adbkey").exists()

    /**
     * Installs an APK through ADB with no confirmation screen. For Shift itself, the install runs
     * in the background on the TV and reopens Shift afterwards. Returns false if ADB isn't usable.
     * Call off the main thread.
     */
    fun silentInstall(context: Context, apk: File, packageName: String?): Boolean {
        if (!isSetUp(context)) return false
        val keys = runCatching { keyPair(context) }.getOrNull() ?: return false
        return runCatching {
            Dadb.create("127.0.0.1", 5555, keys, connectTimeout = 3_000, socketTimeout = 60_000).use { adb ->
                if (packageName == context.packageName) {
                    val remote = "/data/local/tmp/shifttv-update.apk"
                    if (adb.push(apk, remote) !is dadb.SyncResult.Success) return@use false
                    // Shift is replaced (and closed) mid-install, so the TV finishes it on its own.
                    adb.shell(
                        "nohup sh -c 'sleep 1; pm install -r \"$remote\" && rm \"$remote\"; " +
                            "am start -n ${context.packageName}/.MainActivity' >/dev/null 2>&1 &",
                    )
                    true
                } else {
                    adb.install(apk, "-r") is dadb.InstallResult.Success
                }
            }
        }.getOrDefault(false)
    }

    /** Runs shell commands over ADB and returns each one's output, or null if ADB isn't usable. Call off the main thread. */
    fun shell(context: Context, vararg commands: String): List<String>? {
        if (!isSetUp(context)) { lastShellError = "one-press setup hasn't been run"; return null }
        val keys = runCatching { keyPair(context) }.getOrNull() ?: return null
        return runCatching {
            Dadb.create("127.0.0.1", 5555, keys, connectTimeout = 3_000, socketTimeout = 30_000).use { adb ->
                commands.map { adb.shell(it).allOutput }
            }
        }.onSuccess { lastShellError = null }.onFailure { e ->
            lastShellError = if (e is ConnectException || e.cause is ConnectException) "the TV refused the connection (ADB debugging off, or this Fire OS no longer lets apps use it)"
            else e.message ?: e.javaClass.simpleName
        }.getOrNull()
    }

    /** Why the last [shell] failed, in words, or null if it worked. */
    @Volatile var lastShellError: String? = null

    /** Runs the grants. Blocks until the viewer answers the TV's "Allow debugging?" prompt. Call off the main thread. */
    fun run(context: Context): Result {
        val keys = runCatching { keyPair(context) }.getOrElse { return Result.Failed("Couldn't create a key: ${it.message}") }
        val hosts = listOf("127.0.0.1", "localhost")
        var lastError: Throwable? = null
        for (host in hosts) {
            try {
                Dadb.create(host, 5555, keys, connectTimeout = 5_000, socketTimeout = 90_000).use { adb ->
                    // Each grant is independent; one that doesn't apply on this TV doesn't stop the rest.
                    commands(context.packageName).forEach { cmd -> runCatching { adb.shell(cmd) } }
                }
                return Result.Done
            } catch (e: Throwable) {
                lastError = e
                if (e is ConnectException || e.cause is ConnectException) continue
            }
        }
        val e = lastError
        return if (e is ConnectException || e?.cause is ConnectException) Result.DebuggingOff
        else Result.Failed(e?.message ?: "unknown error")
    }
}

/** Runs [SelfSetup] with a dialog that tells the viewer what to press on the TV's prompt. */
@androidx.compose.runtime.Composable
fun OnePressSetupDialog(onFinished: (Boolean) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var result by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<SelfSetup.Result?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { SelfSetup.run(context) }
    }
    val r = result
    ShiftDialog(title = "Setting up Shift TV", onDismiss = { if (r != null) onFinished(r is SelfSetup.Result.Done) }, width = 560.dp) { focus ->
        when (r) {
            null -> {
                androidx.tv.material3.Text(
                    "A box will ask to allow USB debugging. Tick \"Always allow from this computer\", then choose OK. " +
                        "That lets Shift TV turn on its own permissions (USB games, recently used apps, installs, Wi-Fi name).",
                    color = androidx.compose.ui.graphics.Color.White,
                )
                androidx.tv.material3.Text("Waiting for your answer…", color = QuietText)
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.focusRequesterIf(focus, false))
            }
            SelfSetup.Result.Done -> {
                androidx.tv.material3.Text("Done. Shift TV now has the permissions it needs. You can turn ADB debugging off again in Fire TV settings if you like.", color = androidx.compose.ui.graphics.Color.White)
                DialogButton("OK", androidx.compose.ui.Modifier.focusRequesterIf(focus, true)) { onFinished(true) }
            }
            SelfSetup.Result.DebuggingOff -> {
                androidx.tv.material3.Text(
                    "ADB debugging is off. Turn it on in Fire TV Settings → My Fire TV → Developer options → ADB debugging, then try again. " +
                        "(If Developer options is missing, open My Fire TV → About and press OK on the TV's name 7 times.)",
                    color = androidx.compose.ui.graphics.Color.White,
                )
                DialogButton("OK", androidx.compose.ui.Modifier.focusRequesterIf(focus, true)) { onFinished(false) }
            }
            is SelfSetup.Result.Failed -> {
                androidx.tv.material3.Text("Setup didn't finish: ${r.reason}. If you chose Cancel on the prompt, try again and choose OK.", color = androidx.compose.ui.graphics.Color.White)
                DialogButton("OK", androidx.compose.ui.Modifier.focusRequesterIf(focus, true)) { onFinished(false) }
            }
        }
    }
}
