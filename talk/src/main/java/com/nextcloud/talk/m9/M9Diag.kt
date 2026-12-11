/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * M9: persisted diagnostics for the call test build only ([enabled] is set by the host and stays false in the
 * store build). The push path runs while nobody is attached to adb, so what failed (class and message, never the
 * push, a token or a password) is kept in a small file the tester can pull:
 * /sdcard/Android/data/<app id>/files/m9-calls-diag.log. The last [MAX_BYTES] are kept.
 */
object M9Diag {
    private const val FILE = "m9-calls-diag.log"
    private const val MAX_BYTES = 64 * 1024L

    @Volatile
    var enabled = false

    /**
     * Test switch (call test build only): an empty file named force-<what> next to the log makes the code path
     * [what] fail on purpose, so the fallbacks (floor, ring without the room) can be proven on an emulator.
     */
    fun forced(context: Context, what: String): Boolean =
        enabled && runCatching { File(context.getExternalFilesDir(null) ?: context.filesDir, "force-$what").exists() }
            .getOrDefault(false)

    @Synchronized
    fun log(context: Context, tag: String, message: String, error: Throwable? = null) {
        Log.w(tag, message, error)
        if (!enabled) return
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            val file = File(dir, FILE)
            if (file.length() > MAX_BYTES) file.writeText(file.readText().takeLast((MAX_BYTES / 2).toInt()))
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            val cause = error?.let { " | ${it.javaClass.name}: ${it.message}" } ?: ""
            file.appendText("$stamp $tag $message$cause\n")
        }
    }
}
