/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.talk

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ConversasGateTest {
    private class MemStore : GateStore {
        val map = mutableMapOf<String, GateState>()
        override fun get(account: String) = map[account]
        override fun put(account: String, state: GateState) { map[account] = state }
        override fun remove(account: String) { map.remove(account) }
    }

    private var clock = 1_000_000L
    private val store = MemStore()
    private val answers = mutableMapOf<String, ProbeResult>()
    private val probed = mutableListOf<String>()
    private val gate = ConversasGate(store, { probed += it; answers[it] ?: ProbeResult.UNKNOWN }, { clock })

    @Test fun `account without a result stays hidden until the first probe`() = runBlocking {
        assertFalse(gate.isAvailable("a@x"))
        assertTrue(gate.needsRefresh("a@x"))
        answers["a@x"] = ProbeResult.AVAILABLE
        assertTrue(gate.refresh("a@x"))
        assertTrue(gate.isAvailable("a@x"))
    }

    @Test fun `unavailable answer hides it and is remembered`() = runBlocking {
        answers["a@x"] = ProbeResult.UNAVAILABLE
        assertFalse(gate.check("a@x"))
        assertFalse(gate.needsRefresh("a@x"))
        gate.check("a@x")
        assertEquals(1, probed.size) // second check used the stored answer
    }

    @Test fun `plan upgrade is noticed, unavailable expires in 15 min and a push re-probes after 2 min`() = runBlocking {
        answers["a@x"] = ProbeResult.UNAVAILABLE
        assertFalse(gate.check("a@x"))
        clock += 60_000
        assertFalse(gate.checkForPush("a@x")) // too soon: stored answer
        assertEquals(1, probed.size)
        answers["a@x"] = ProbeResult.AVAILABLE
        clock += 2 * 60_000
        assertTrue(gate.checkForPush("a@x")) // push is the upgrade signal
        assertEquals(2, probed.size)
        // and without a push, the menu notices after 15 min
        answers["b@x"] = ProbeResult.UNAVAILABLE
        gate.refresh("b@x")
        clock += ConversasGate.UNAVAILABLE_MS + 1
        assertTrue(gate.needsRefresh("b@x"))
    }

    @Test fun `offline keeps the last known answer and a new account stays hidden`() = runBlocking {
        answers["a@x"] = ProbeResult.AVAILABLE
        gate.refresh("a@x")
        answers["a@x"] = ProbeResult.UNKNOWN
        clock += ConversasGate.DAY_MS + 1
        assertTrue(gate.needsRefresh("a@x"))
        assertTrue(gate.refresh("a@x")) // offline: still available
        assertFalse(gate.refresh("new@x")) // never answered: hidden
    }

    @Test fun `expired result is probed again and can flip`() = runBlocking {
        answers["a@x"] = ProbeResult.AVAILABLE
        gate.check("a@x")
        clock += ConversasGate.DAY_MS - 1
        assertFalse(gate.needsRefresh("a@x"))
        clock += 2
        assertTrue(gate.needsRefresh("a@x"))
        answers["a@x"] = ProbeResult.UNAVAILABLE // the plan changed to Basic
        assertFalse(gate.check("a@x"))
        assertEquals(2, probed.size)
    }

    @Test fun `results are per account and forget drops only that account`() = runBlocking {
        answers["full@x"] = ProbeResult.AVAILABLE
        answers["basic@x"] = ProbeResult.UNAVAILABLE
        gate.check("full@x"); gate.check("basic@x")
        assertTrue(gate.isAvailable("full@x"))
        assertFalse(gate.isAvailable("basic@x"))
        gate.forget("full@x")
        assertFalse(gate.isAvailable("full@x"))
        assertTrue(gate.needsRefresh("full@x"))
        assertFalse(store.map.keys.any { it == "full@x" })
        assertTrue(store.map.containsKey("basic@x"))
    }

    // --- the HTTP probe, with canned answers instead of a network ---

    private fun client(vararg replies: Pair<Int, String>?): OkHttpClient {
        var i = 0
        return OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val r = replies[i++] ?: throw IOException("no route to host")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(r.first).message("m")
                .body(r.second.toResponseBody("application/json".toMediaType())).build()
        }).build()
    }

    private val withSpreed = 200 to """{"ocs":{"data":{"capabilities":{"spreed":{"features":[]}}}}}"""
    private val noSpreed = 200 to """{"ocs":{"data":{"capabilities":{"files":{}}}}}"""

    private fun probe(vararg replies: Pair<Int, String>?) =
        runBlocking { ConversasProbe(client(*replies), "https://box.test", "Basic x").run() }

    @Test fun `probe 200 on the room list is available`() = assertEquals(ProbeResult.AVAILABLE, probe(withSpreed, 200 to "{}"))

    @Test fun `probe 403 on the room list is unavailable`() = assertEquals(ProbeResult.UNAVAILABLE, probe(withSpreed, 403 to ""))

    @Test fun `probe 404 on the room list is unavailable`() = assertEquals(ProbeResult.UNAVAILABLE, probe(withSpreed, 404 to ""))

    @Test fun `probe without the spreed capability is unavailable`() = assertEquals(ProbeResult.UNAVAILABLE, probe(noSpreed))

    @Test fun `probe network error is unknown`() = assertEquals(ProbeResult.UNKNOWN, probe(null))

    @Test fun `probe network error on the room list is unknown`() = assertEquals(ProbeResult.UNKNOWN, probe(withSpreed, null))

    @Test fun `probe 500 and 401 do not decide`() {
        assertEquals(ProbeResult.UNKNOWN, probe(withSpreed, 500 to ""))
        assertEquals(ProbeResult.UNKNOWN, probe(withSpreed, 401 to ""))
    }

    @Test fun `capabilities that are not OCS json do not decide`() =
        assertEquals(ProbeResult.AVAILABLE, probe(200 to "<html>proxy</html>", 200 to "{}"))

    @Test fun `call push with no result and an unanswered probe is not dropped, a chat push still is`() = runBlocking {
        // no answers: the probe is UNKNOWN (cold radio)
        assertFalse(gate.checkForPush("a@x"))
        assertTrue(gate.checkForPush("a@x", failOpen = true))
    }

    @Test fun `call push with a stored or probed no-Conversas answer is dropped`() = runBlocking {
        answers["a@x"] = ProbeResult.UNAVAILABLE
        assertFalse(gate.checkForPush("a@x", failOpen = true)) // probed UNAVAILABLE
        answers["a@x"] = ProbeResult.UNKNOWN
        assertFalse(gate.checkForPush("a@x", failOpen = true)) // stored UNAVAILABLE
    }

    @Test fun `floor decision enters only when the Conversas presentation fails or throws`() {
        val log = mutableListOf<String>()
        var floors = 0
        assertTrue(ConversasPush.presentOrFloor({ true }, { floors++; true }, { log += it }))
        assertEquals(0, floors)
        assertTrue(ConversasPush.presentOrFloor({ false }, { floors++; true }, { log += it }))
        assertTrue(ConversasPush.presentOrFloor({ error("boom") }, { floors++; true }, { log += it }))
        assertEquals(2, floors)
        assertEquals(2, log.size)
        assertFalse(ConversasPush.presentOrFloor({ false }, { false }, { }))
    }

    @Test fun `floor parses the call push and survives a push without a token`() {
        val push = CallFloor.parse("""{"app":"spreed","type":"call","subject":"Ana","id":"tok123","nid":42}""")
        assertEquals(CallFloor.Push("tok123", "Ana", 42), push)
        assertEquals(null, CallFloor.parse("""{"app":"spreed","type":"call"}"""))
    }
}
