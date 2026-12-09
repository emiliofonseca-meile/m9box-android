/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.content.Context
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.util.Log

/**
 * M9: every home-screen shortcut of the Talk must open through [M9EntryActivity] (account bridge and plan gate first).
 * Upstream's shortcuts started the chat or the list directly, and outlive an account switch or removal.
 */
object M9Shortcuts {
    private const val TAG = "M9Shortcuts"
    private const val NOTE_TO_SELF_ID = "NOTE_TO_SELF_SHORTCUT_ID"
    private val PREFIXES = listOf("conversation_", "direct_share_")

    /** A Talk shortcut that skips the entry activity: the old note-to-self one or a conversation one. */
    internal fun isForeign(id: String, targetClass: String?): Boolean =
        (id == NOTE_TO_SELF_ID || PREFIXES.any { id.startsWith(it) }) && targetClass != M9EntryActivity::class.java.name

    /** Removes the dynamic shortcuts and disables the pinned ones that do not go through the entry activity. */
    fun sweep(context: Context) {
        runCatching {
            val manager = context.getSystemService(ShortcutManager::class.java) ?: return
            fun bad(list: List<ShortcutInfo>) =
                list.filter { isForeign(it.id, it.intent?.component?.className) }.map { it.id }
            val dynamic = bad(manager.dynamicShortcuts)
            if (dynamic.isNotEmpty()) manager.removeDynamicShortcuts(dynamic)
            val pinned = bad(manager.pinnedShortcuts)
            if (pinned.isNotEmpty()) manager.disableShortcuts(pinned)
        }.onFailure { Log.w(TAG, "shortcut sweep failed", it) }
    }
}
