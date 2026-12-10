/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.os.Build
import android.text.InputFilter
import android.widget.TextView
import androidx.emoji2.text.EmojiCompat
import androidx.emoji2.viewsintegration.EmojiTextViewHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SafeEmojiTest {
    private val text = "ola 😀"

    // The unit-test android.jar has SDK_INT = 0 and emoji2 picks its no-op helpers below API 19: set it (static final).
    private fun sdk(value: Int) {
        val unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
            .get(null) as sun.misc.Unsafe
        val field = Build.VERSION::class.java.getField("SDK_INT")
        unsafe.putInt(unsafe.staticFieldBase(field), unsafe.staticFieldOffset(field), value)
    }

    @Before fun api34() = sdk(34)

    @After fun reset() {
        EmojiCompat.reset(null as EmojiCompat?)
        sdk(0)
    }

    @Test fun `without EmojiCompat configured the text comes back untouched and nothing throws`() {
        assertFalse(SafeEmoji.ready())
        assertSame(text, SafeEmoji.process(text))
        assertNull(SafeEmoji.process(null))
    }

    @Test fun `no font provider configures EmojiCompat in the failed state and the text comes back untouched`() {
        SafeEmoji.init(null)
        assertTrue(EmojiCompat.isConfigured())
        assertEquals(EmojiCompat.LOAD_STATE_FAILED, EmojiCompat.get().loadState)
        assertFalse(SafeEmoji.ready())
        assertSame(text, SafeEmoji.process(text))
    }

    // What the layouts' EmojiTextView does on every setText: the input filter asks EmojiCompat.get() for the state.
    @Test fun `the EmojiTextView input filter does not throw with the failed config`() {
        SafeEmoji.init(null)
        val filter = EmojiTextViewHelper(TextView(null), true).getFilters(arrayOf<InputFilter>()).single()
        assertEquals(text, filter.filter(text, 0, text.length, null, 0, 0).toString())
    }

    @Test fun `the EmojiTextView input filter throws when EmojiCompat is not configured (what init prevents)`() {
        val filter = EmojiTextViewHelper(TextView(null), true).getFilters(arrayOf<InputFilter>()).single()
        val error = runCatching { filter.filter(text, 0, text.length, null, 0, 0) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
    }

    @Test fun `the EmojiTextView transformation method does not throw with the failed config`() {
        SafeEmoji.init(null)
        val method = EmojiTextViewHelper(TextView(null), true).wrapTransformationMethod(null)
        assertEquals(text, method!!.getTransformation(text, TextView(null)).toString())
    }
}
