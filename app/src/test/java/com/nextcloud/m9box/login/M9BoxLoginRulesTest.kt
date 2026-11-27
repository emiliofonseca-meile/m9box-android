/*
 * M9 Box - e-mail and password login
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.login

import com.owncloud.android.lib.common.operations.RemoteOperationResult.ResultCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class M9BoxLoginRulesTest {

    private fun server(raw: String): String? =
        M9BoxLoginRules.domainOf(M9BoxLoginRules.normalizeEmail(raw))?.let(M9BoxLoginRules::serverUrl)

    @Test
    fun serverComesFromTheEmailDomain() {
        assertEquals("https://box.empresa.com.br", server("ana@empresa.com.br"))
        // secondary domain: box.<secondary> is an alias of the main domain's instance
        assertEquals("https://box.filial.com.br", server("joao.silva@filial.com.br"))
        assertEquals("https://box.empresa-x.com", server("a.b+c@empresa-x.com"))
    }

    @Test
    fun emailIsTrimmedAndLowerCased() {
        assertEquals("ana@empresa.com.br", M9BoxLoginRules.normalizeEmail("  Ana@EMPRESA.com.BR \n"))
        assertEquals("https://box.empresa.com.br", server("  Ana@EMPRESA.com.BR "))
    }

    @Test
    fun unusableEmailsGiveNoServer() {
        listOf(
            "",
            "ana",
            "@empresa.com.br",
            "ana@",
            "ana@empresa",
            "ana@@empresa.com.br",
            "ana@x@empresa.com.br",
            "an a@empresa.com.br",
            "ana@empresa..com.br",
            "ana@.empresa.com.br",
            "ana@empresa.com.br.",
            "ana@-empresa.com.br",
            "ana@empresa_x.com.br",
            "ana@https://empresa.com.br",
            "ana@empresa.com.br/x",
            "ana@empresá.com.br"
        ).forEach { assertNull(it, server(it)) }
    }

    @Test
    fun onlyAVerifiedHttpsBoxGetsThePassword() {
        assertNull(M9BoxLoginRules.serverCheckError(ResultCode.OK_SSL))
        assertEquals(M9BoxLoginError.NO_BOX, M9BoxLoginRules.serverCheckError(ResultCode.OK_NO_SSL))
        assertEquals(
            M9BoxLoginError.NO_BOX,
            M9BoxLoginRules.serverCheckError(ResultCode.OK_REDIRECT_TO_NON_SECURE_CONNECTION)
        )
        assertEquals(
            M9BoxLoginError.NO_BOX,
            M9BoxLoginRules.serverCheckError(ResultCode.SSL_RECOVERABLE_PEER_UNVERIFIED)
        )
        assertEquals(M9BoxLoginError.NO_BOX, M9BoxLoginRules.serverCheckError(ResultCode.HOST_NOT_AVAILABLE))
        assertEquals(M9BoxLoginError.NO_BOX, M9BoxLoginRules.serverCheckError(ResultCode.INSTANCE_NOT_CONFIGURED))
        assertEquals(M9BoxLoginError.MAINTENANCE, M9BoxLoginRules.serverCheckError(ResultCode.MAINTENANCE_MODE))
        assertEquals(M9BoxLoginError.NO_NETWORK, M9BoxLoginRules.serverCheckError(ResultCode.NO_NETWORK_CONNECTION))
        assertEquals(M9BoxLoginError.NO_NETWORK, M9BoxLoginRules.serverCheckError(ResultCode.TIMEOUT))
    }

    @Test
    fun appPasswordFailuresAreTold() {
        assertEquals(
            M9BoxLoginError.WRONG_PASSWORD,
            M9BoxLoginRules.appPasswordError(401, ResultCode.UNAUTHORIZED)
        )
        assertEquals(
            M9BoxLoginError.TOO_MANY_ATTEMPTS,
            M9BoxLoginRules.appPasswordError(429, ResultCode.UNHANDLED_HTTP_CODE)
        )
        assertEquals(M9BoxLoginError.NO_NETWORK, M9BoxLoginRules.appPasswordError(0, ResultCode.TIMEOUT))
        assertEquals(
            M9BoxLoginError.PASSWORD_REFUSED,
            M9BoxLoginRules.appPasswordError(403, ResultCode.FORBIDDEN)
        )
        assertEquals(
            M9BoxLoginError.PASSWORD_REFUSED,
            M9BoxLoginRules.appPasswordError(302, ResultCode.UNHANDLED_HTTP_CODE)
        )
        assertEquals(M9BoxLoginError.PASSWORD_REFUSED, M9BoxLoginRules.appPasswordError(200, ResultCode.OK))
    }
}
