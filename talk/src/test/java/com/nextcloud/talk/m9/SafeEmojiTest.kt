/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SafeEmojiTest {
    @Test fun `without EmojiCompat configured the text comes back untouched and nothing throws`() {
        val text = "ola 😀"
        assertFalse(SafeEmoji.ready())
        assertSame(text, SafeEmoji.process(text))
        assertNull(SafeEmoji.process(null))
    }
}
