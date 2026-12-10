/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.push

import com.owncloud.android.datamodel.ArbitraryDataProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test

/** Conta removida e readicionada: o estado KEY_PUSH velho (mesmo token) impedia registrar de novo no proxy. */
class ForgetAccountTest {
    private val account = "b@box.example"
    private val server = "https://box.example"
    private val stored =
        """{"pushToken":"tok","deviceIdentifier":"dev","deviceIdentifierSignature":"sig","userPublicKey":"pub",""" +
            """"shouldBeDeleted":false}"""

    private val calls = mutableListOf<List<String>>()
    private fun proxy(ok: Boolean): (String, String, String, String) -> Boolean = { a, b, c, d ->
        calls += listOf(a, b, c, d)
        ok
    }

    @Test fun `unregisters at the proxy and forgets the stored push state`() {
        val provider = mockk<ArbitraryDataProvider>(relaxed = true)
        every { provider.getValue(account, "push") } returns stored

        PushProxy.forgetAccount(provider, account, server, proxy(true))

        assertEquals(listOf(listOf(server, "dev", "sig", "pub")), calls)
        verify(exactly = 1) { provider.deleteKeyForAccount(account, "push") }
    }

    @Test fun `forgets the state even when the proxy did not answer`() {
        val provider = mockk<ArbitraryDataProvider>(relaxed = true)
        every { provider.getValue(account, "push") } returns stored

        PushProxy.forgetAccount(provider, account, server, proxy(false))

        verify(exactly = 1) { provider.deleteKeyForAccount(account, "push") }
    }

    @Test fun `an account that never registered touches nothing`() {
        val provider = mockk<ArbitraryDataProvider>(relaxed = true)
        every { provider.getValue(account, "push") } returns ""

        PushProxy.forgetAccount(provider, account, server, proxy(true))

        assertEquals(emptyList<List<String>>(), calls)
        verify(exactly = 0) { provider.deleteKeyForAccount(any(), any()) }
    }
}
