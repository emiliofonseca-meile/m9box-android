/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallPushTest {
    private val answerLinks = listOf("https://box.mav.com.br/index.php/call/abc123#direct-call", "https://x/dismiss")

    @Test
    fun `active Talk call rings`() {
        assertTrue(CallPush.isRinging("spreed", "call", answerLinks))
    }

    @Test
    fun `missed call has the same type but no answer link and does not ring`() {
        assertFalse(CallPush.isRinging("spreed", "call", emptyList()))
        assertFalse(CallPush.isRinging("spreed", "call", listOf(null, "https://x/dismiss")))
    }

    @Test
    fun `chat and other apps do not ring`() {
        assertFalse(CallPush.isRinging("spreed", "chat", answerLinks))
        assertFalse(CallPush.isRinging("spreed", "room", answerLinks))
        assertFalse(CallPush.isRinging("deck", "call", answerLinks))
        assertFalse(CallPush.isRinging(null, null, answerLinks))
    }

    @Test
    fun `join url goes straight into the call`() {
        assertEquals(
            "https://box.mav.com.br/index.php/call/abc123#direct-call",
            CallPush.joinUrl("https://box.mav.com.br/", "abc123")
        )
        assertEquals(
            "https://h.example:8443/sub/index.php/call/T0k#direct-call",
            CallPush.joinUrl("https://h.example:8443/sub", "T0k")
        )
    }

    @Test
    fun `join url rejects a token that is not alphanumeric`() {
        assertNull(CallPush.joinUrl("https://box.mav.com.br", null))
        assertNull(CallPush.joinUrl("https://box.mav.com.br", ""))
        assertNull(CallPush.joinUrl("https://box.mav.com.br", "../evil?x=1"))
    }
}
