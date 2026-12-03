/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M9AccountPolicyTest {
    private fun acc(login: String, base: String) = M9Account("$login@host", base, login, login, "pw", null)
    private fun row(id: Long, login: String, base: String) = TalkUserRef(id, login, base)

    @Test fun `prune drops only the accounts the app no longer has`() {
        val talk = listOf(row(1, "ana", "https://a.box"), row(2, "bia", "https://b.box"), row(3, "ana", "https://c.box"))
        val app = listOf(acc("ana", "https://a.box"))
        assertEquals(listOf(2L, 3L), M9AccountPolicy.staleUsers(talk, app))
    }

    @Test fun `same login on another server is another account`() {
        val talk = listOf(row(1, "ana", "https://a.box"))
        assertEquals(listOf(1L), M9AccountPolicy.staleUsers(talk, listOf(acc("ana", "https://other.box"))))
    }

    @Test fun `trailing slash and spaces do not make a different account`() {
        val talk = listOf(row(1, "ana", "https://a.box/"))
        assertTrue(M9AccountPolicy.staleUsers(talk, listOf(acc("ana", " https://a.box "))).isEmpty())
    }

    @Test fun `no app accounts drops everything and no talk users drops nothing`() {
        assertEquals(listOf(1L, 2L), M9AccountPolicy.staleUsers(listOf(row(1, "a", "https://x"), row(2, "b", "https://x")), emptyList()))
        assertTrue(M9AccountPolicy.staleUsers(emptyList(), listOf(acc("a", "https://x"))).isEmpty())
    }

    @Test fun `shared caches are wiped when the account changes, not when it stays`() {
        val next = acc("bia", "https://b.box")
        assertTrue(M9AccountPolicy.mustWipeSharedCaches(row(1, "ana", "https://a.box"), next))
        assertTrue(M9AccountPolicy.mustWipeSharedCaches(row(1, "bia", "https://other.box"), next))
        assertFalse(M9AccountPolicy.mustWipeSharedCaches(row(2, "bia", "https://b.box/"), next))
        assertFalse(M9AccountPolicy.mustWipeSharedCaches(null, next)) // first open: nothing to carry over
    }

    @Test fun `a screen opened for one account closes once the app is on another`() {
        assertTrue(M9AccountPolicy.screenStillValid("ana@a.box", "ana@a.box"))
        assertFalse(M9AccountPolicy.screenStillValid("ana@a.box", "bia@b.box"))
        assertFalse(M9AccountPolicy.screenStillValid("ana@a.box", null)) // account removed, none selected
        assertTrue(M9AccountPolicy.screenStillValid(null, "bia@b.box")) // not opened through the bridge
    }
}
