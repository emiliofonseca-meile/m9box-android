/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.push

import okhttp3.FormBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test

class PushProxyTest {
    private fun fields(body: FormBody) = (0 until body.size).associate { body.name(it) to body.value(it) }

    @Test
    fun `proxy lives under the account server`() {
        assertEquals("https://box.mav.com.br/m9push", PushProxy.url("https://box.mav.com.br"))
        assertEquals("https://box.mav.com.br/m9push", PushProxy.url("https://box.mav.com.br/"))
        assertEquals("https://h.example:8443/sub/m9push", PushProxy.url("https://h.example:8443/sub/"))
    }

    @Test
    fun `register posts the official fields plus platform fcm`() {
        val r = PushProxy.registerRequest("https://box.mav.com.br/", "tok", "dev", "sig", "pub", "UA/1")
        assertEquals("POST", r.method)
        assertEquals("https://box.mav.com.br/m9push/devices", r.url.toString())
        assertEquals("UA/1", r.header("User-Agent"))
        assertEquals(
            mapOf(
                "pushToken" to "tok",
                "deviceIdentifier" to "dev",
                "deviceIdentifierSignature" to "sig",
                "userPublicKey" to "pub",
                "platform" to "fcm"
            ),
            fields(r.body as FormBody)
        )
    }

    @Test
    fun `unregister deletes with identifier, signature and key only`() {
        val r = PushProxy.unregisterRequest("https://box.mav.com.br", "dev", "sig", "pub")
        assertEquals("DELETE", r.method)
        assertEquals("https://box.mav.com.br/m9push/devices", r.url.toString())
        assertEquals(
            mapOf("deviceIdentifier" to "dev", "deviceIdentifierSignature" to "sig", "userPublicKey" to "pub"),
            fields(r.body as FormBody)
        )
        Buffer().also { (r.body as FormBody).writeTo(it) } // body serializes without error
    }
}
