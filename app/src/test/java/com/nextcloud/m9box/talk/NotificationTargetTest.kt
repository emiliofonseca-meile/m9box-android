/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.talk

import com.nextcloud.talk.m9.M9Account
import com.nextcloud.talk.m9.TalkUserRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationTargetTest {
    private fun acc(login: String) = M9Account("$login@x.com", "https://x.com/", login, login, "pw", null)
    private val all = listOf(acc("a"), acc("b"))

    @Test
    fun namedTalkUserPicksItsAccount() {
        val ref = TalkUserRef(2, "b", "https://x.com")
        assertEquals("b@x.com", ConversasNative.pickNotificationTarget(2, ref, all, "a@x.com")?.accountName)
    }

    @Test
    fun namedTalkUserWhoseRowIsGoneOpensNothingNotTheCurrentAccount() {
        assertNull(ConversasNative.pickNotificationTarget(2, null, all, "a@x.com"))
    }

    @Test
    fun namedRowOfAnAccountTheAppLostOpensNothing() {
        val ref = TalkUserRef(3, "c", "https://x.com")
        assertNull(ConversasNative.pickNotificationTarget(3, ref, all, "a@x.com"))
    }

    @Test
    fun unnamedNotificationUsesTheCurrentAccount() {
        assertEquals("a@x.com", ConversasNative.pickNotificationTarget(0, null, all, "a@x.com")?.accountName)
    }
}
