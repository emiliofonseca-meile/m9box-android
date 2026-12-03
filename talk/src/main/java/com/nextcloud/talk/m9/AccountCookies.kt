/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import okio.ByteString.Companion.decodeBase64
import java.util.concurrent.ConcurrentHashMap

/**
 * M9: the Talk's session cookie, kept apart per account (design section 4).
 *
 * The server only gives a logged-in user a Talk session through the PHP session cookie; without it the chat poll never
 * refreshes the ping (the server pushes with the chat open) and joinCall fails. One shared jar made the server answer as
 * the last account (the cookie beats Basic), and two accounts can live on the same server, so the key is not the URL:
 * it is the account of the request, read from its Basic header. The key is `user@host:port`, no password.
 * ponytail: one cookie per name per account; redirects hide their Set-Cookie from an application interceptor (the Talk API does not redirect).
 */
class AccountCookies : Interceptor {
    // account key -> cookie name -> cookie
    private val jars = ConcurrentHashMap<String, MutableMap<String, Cookie>>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val key = keyOf(request.header("Authorization"), request.url.host, request.url.port)
            ?: return chain.proceed(request)
        val jar = jars.getOrPut(key) { ConcurrentHashMap() }
        val now = System.currentTimeMillis()
        val cookie = jar.values.filter { it.expiresAt > now && it.matches(request.url) }
            .joinToString("; ") { "${it.name}=${it.value}" }
        val out = if (cookie.isEmpty()) request else request.newBuilder().header("Cookie", cookie).build()
        val response = chain.proceed(out)
        for (c in Cookie.parseAll(request.url, response.headers)) {
            if (c.expiresAt <= now) jar.remove(c.name) else jar[c.name] = c
        }
        return response
    }

    /** Forgets the cookies of one account (it was removed from the app). */
    fun clear(loginName: String, baseUrl: String) {
        val url = baseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return
        jars.remove("$loginName@${url.host}:${url.port}")
    }

    /** Forgets the cookies of every account that is not in [keep] (login name to base url). */
    fun retainOnly(keep: Collection<Pair<String, String>>) {
        val kept = keep.mapNotNull { (login, base) ->
            base.trim().trimEnd('/').toHttpUrlOrNull()?.let { "$login@${it.host}:${it.port}" }
        }.toSet()
        jars.keys.retainAll(kept)
    }


    companion object {
        /** `user@host:port` from a `Basic` header, or null when the request has no user. */
        fun keyOf(authorization: String?, host: String, port: Int): String? {
            if (authorization == null || !authorization.startsWith("Basic ", ignoreCase = true)) return null
            val decoded = authorization.substring(6).trim().decodeBase64()?.utf8() ?: return null
            val user = decoded.substringBefore(':', "")
            return if (user.isEmpty()) null else "$user@$host:$port"
        }
    }
}
