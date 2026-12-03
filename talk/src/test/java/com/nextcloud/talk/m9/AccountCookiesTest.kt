/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.Credentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountCookiesTest {
    private val jar = AccountCookies()
    /** The last Cookie header the "server" saw, and what Set-Cookie it answers with. */
    private var seen: String? = null
    private var setCookie: String? = null
    private val client = OkHttpClient.Builder()
        .addInterceptor(jar)
        .addInterceptor(Interceptor { chain ->
            seen = chain.request().header("Cookie")
            val b = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("{}".toResponseBody())
            setCookie?.let { b.addHeader("Set-Cookie", it) }
            b.build()
        }).build()

    private fun call(user: String, host: String = "box.test", withAuth: Boolean = true) {
        val r = Request.Builder().url("https://$host/ocs/v2.php/x")
        if (withAuth) r.header("Authorization", Credentials.basic(user, "pw"))
        client.newCall(r.build()).execute().close()
    }

    @Test fun `two accounts on the same server never see each other's session`() {
        setCookie = "sid=AAA; Path=/; Secure; HttpOnly"; call("appreview")
        setCookie = "sid=BBB; Path=/; Secure; HttpOnly"; call("appreview2")
        setCookie = null
        call("appreview"); assertEquals("sid=AAA", seen)
        call("appreview2"); assertEquals("sid=BBB", seen)
        call("appreview"); assertEquals("sid=AAA", seen)
    }

    @Test fun `same login on another server is another jar, and a request with no user keeps none`() {
        setCookie = "sid=AAA; Path=/"; call("ana", "a.test")
        setCookie = null
        call("ana", "b.test"); assertNull(seen)
        call("ana", "a.test", withAuth = false); assertNull(seen)
        call("ana", "a.test"); assertEquals("sid=AAA", seen)
    }

    @Test fun `clearing or pruning an account drops its cookie only`() {
        setCookie = "sid=AAA; Path=/"; call("ana")
        setCookie = "sid=BBB; Path=/"; call("bia")
        setCookie = null
        jar.clear("ana", "https://box.test/")
        call("ana"); assertNull(seen)
        call("bia"); assertEquals("sid=BBB", seen)
        jar.retainOnly(listOf("ana" to "https://box.test"))
        call("bia"); assertNull(seen)
    }

    @Test fun `an expired Set-Cookie removes the cookie`() {
        setCookie = "sid=AAA; Path=/"; call("ana")
        setCookie = "sid=; Path=/; Max-Age=0"; call("ana")
        setCookie = null
        call("ana"); assertNull(seen)
    }
}
