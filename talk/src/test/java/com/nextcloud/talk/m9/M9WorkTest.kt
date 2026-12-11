/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class M9WorkTest {
    private val accounts = mapOf(1L to "ana", 2L to "bia")

    @Test fun `a queued job resolves the account that queued it, not the current one`() {
        // the current account is bia (2), the upload was queued by ana (1)
        assertEquals("ana", accountForJob(accountIdOfConversation("1@room")) { accounts[it] })
        assertEquals("bia", accountForJob(accountIdOfConversation("2@room")) { accounts[it] })
    }

    @Test fun `a removed or unknown account fails the job without a lookup result`() {
        assertNull(accountForJob(accountIdOfConversation("9@room")) { accounts[it] })
        assertNull(accountForJob(-1L) { accounts[it] })
        assertNull(accountForJob(null) { accounts[it] })
    }

    @Test fun `a malformed conversation id has no account`() {
        assertNull(accountIdOfConversation(null))
        assertNull(accountIdOfConversation(""))
        assertNull(accountIdOfConversation("@room"))
        assertNull(accountIdOfConversation("room"))
        assertEquals(7L, accountIdOfConversation("7@a@b"))
    }

    @Test fun `the push worker input names its account under KEY_NOTIFICATION_USER_ID and the tag matches`() {
        val push = androidx.work.Data.Builder().putLong(com.nextcloud.talk.utils.bundle.BundleKeys.KEY_NOTIFICATION_USER_ID, 7L).build()
        assertEquals(7L, accountIdOfData(push))
        val other = androidx.work.Data.Builder().putLong(com.nextcloud.talk.utils.bundle.BundleKeys.KEY_INTERNAL_USER_ID, 3L).build()
        assertEquals(3L, accountIdOfData(other))
        assertEquals(-1L, accountIdOfData(androidx.work.Data.EMPTY))
    }
}
