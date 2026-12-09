/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M9ShortcutsTest {
    private val entry = M9EntryActivity::class.java.name

    @Test
    fun noteToSelfIsAlwaysForeignUnlessThroughEntry() {
        assertTrue(M9Shortcuts.isForeign("NOTE_TO_SELF_SHORTCUT_ID", "com.nextcloud.talk.chat.ChatActivity"))
        assertTrue(M9Shortcuts.isForeign("conversation_3_abc", "com.nextcloud.talk.conversationlist.ConversationsListActivity"))
        assertTrue(M9Shortcuts.isForeign("conversation_3_abc", null))
    }

    @Test
    fun entryShortcutsAndOtherIdsStay() {
        assertFalse(M9Shortcuts.isForeign("conversation_3_abc", entry))
        assertFalse(M9Shortcuts.isForeign("nextcloud_shortcut_77", "com.owncloud.android.ui.activity.FileDisplayActivity"))
    }
}
