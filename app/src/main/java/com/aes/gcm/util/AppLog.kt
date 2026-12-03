package com.aes.gcm.util

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Logcat plus a small rolling file the user can share from the app ("Share log"), so sensor
 * problems can be diagnosed without a computer. Secrets are never passed to it.
 */
object AppLog {
    private const val MAX_BYTES = 1_500_000L
    @Volatile private var file: File? = null
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun init(context: Context) {
        file = File(context.filesDir, "gcm.log")
    }

    fun logFile(): File? = file

    // Logging must never throw: on plain-JVM unit tests android.util.Log is a stub that does.
    fun i(tag: String, msg: String) { runCatching { android.util.Log.i(tag, msg) }; write("I", tag, msg) }
    fun w(tag: String, msg: String) { runCatching { android.util.Log.w(tag, msg) }; write("W", tag, msg) }
    fun e(tag: String, msg: String) { runCatching { android.util.Log.e(tag, msg) }; write("E", tag, msg) }
    fun d(tag: String, msg: String) { runCatching { android.util.Log.d(tag, msg) } }

    @Synchronized
    private fun write(level: String, tag: String, msg: String) {
        val f = file ?: return
        runCatching {
            if (f.length() > MAX_BYTES) {
                val old = File(f.parentFile, "gcm.old.log")
                old.delete()
                f.renameTo(old)
            }
            f.appendText("${fmt.format(Date())} $level/$tag: $msg\n")
        }
    }
}
