/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.content.Context
import coil.imageLoader
import okhttp3.Cache
import java.io.File

/**
 * M9: where the Talk keeps files outside its database, and how to clear them. Upstream wrote the HTTP cache straight
 * into the app's cache dir and named attachments by file id only, so none of it says which account it belongs to.
 * Everything lives in a few known places, wiped whole when an account goes or changes (they refill on demand).
 */
object TalkCaches {
    private const val ROOT = "m9_conversas"
    private const val SHARED_ATTACHMENTS = "shared_attachments" // same name as FileUtils
    private const val VIDEO_THUMBNAILS = "video_thumbnails" // same name as VideoThumbnailCache

    fun httpDir(context: Context): File = File(context.cacheDir, "$ROOT/http")

    fun imageDir(context: Context): File = File(context.cacheDir, "$ROOT/image")

    /** Outgoing compressed media and voice recordings: nothing of them may outlive the account. */
    fun tmpDir(context: Context): File = File(context.cacheDir, "$ROOT/tmp").also { it.mkdirs() }

    fun wipe(context: Context, httpCache: Cache?) {
        runCatching { httpCache?.evictAll() }
        context.imageLoader.memoryCache?.clear()
        context.imageLoader.diskCache?.clear()
        File(context.cacheDir, "$ROOT/tmp").deleteRecursively()
        File(context.filesDir, "logs").deleteRecursively() // the Talk's own log files (UtilsModule)
        listOf(SHARED_ATTACHMENTS, VIDEO_THUMBNAILS).forEach { File(context.cacheDir, it).deleteRecursively() }
    }
}
