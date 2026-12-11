/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * M9: call test aid. Logs like android.util.Log and also appends the line to a small rolling file, so a real-phone
 * test can be read afterwards without adb attached to the call: the file is in the app's external files dir
 * (adb pull /sdcard/Android/data/<app id>/files/m9-call-log.txt, or the phone's file manager). Lines must carry no
 * token, address or password. Two files of at most [MAX_BYTES]: m9-call-log.txt and m9-call-log.1.txt.
 */
object M9CallLog {
    private const val NAME = "m9-call-log.txt"
    private const val MAX_BYTES = 256 * 1024L
    private val writer = Executors.newSingleThreadExecutor()
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @JvmStatic fun i(tag: String, msg: String) = persist('I', tag, msg, Log.i(tag, msg))

    @JvmStatic fun w(tag: String, msg: String, t: Throwable? = null) = persist('W', tag, msg, Log.w(tag, msg, t), t)

    @JvmStatic fun e(tag: String, msg: String, t: Throwable? = null) = persist('E', tag, msg, Log.e(tag, msg, t), t)

    @Suppress("UNUSED_PARAMETER", "TooGenericExceptionCaught")
    private fun persist(level: Char, tag: String, msg: String, logged: Int, t: Throwable? = null) {
        val app = M9Host.application ?: return
        val line = "${stamp.format(Date())} $level/$tag [${Thread.currentThread().name}] $msg" +
            (t?.let { " | ${it.javaClass.simpleName}: ${it.message}" } ?: "") + "\n"
        writer.execute {
            try {
                val dir = app.getExternalFilesDir(null) ?: app.filesDir
                val file = File(dir, NAME)
                if (file.length() > MAX_BYTES) file.renameTo(File(dir, "m9-call-log.1.txt"))
                File(dir, NAME).appendText(line)
            } catch (e: Exception) {
                // a log must never break a call
            }
        }
    }
}
