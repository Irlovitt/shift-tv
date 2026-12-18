package com.irlovitt.shifttv

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Records what went wrong if Shift ever closes unexpectedly, so the next launch can show it
 * (for troubleshooting without a computer). Kept on the TV only.
 */
object CrashLog {
    private fun file(context: Context) = File(context.filesDir, "last_crash.txt")

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                file(app).writeText("Build ${Updater.installedVersionCode(app)} · ${java.util.Date()}\n${sw.toString().take(6000)}")
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** The last crash, once; it's cleared after being read. */
    fun takeLast(context: Context): String? {
        val f = file(context)
        if (!f.exists()) return null
        return f.readText().also { f.delete() }
    }
}
