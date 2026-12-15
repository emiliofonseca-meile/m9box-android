/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.talk

import com.nextcloud.m9box.talk.M9CallLink.Pick
import com.nextcloud.m9box.talk.M9CallLink.Room
import com.nextcloud.talk.m9.M9Account
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M9CallLinkTest {
    private fun ok(raw: String) = M9CallLink.parse(raw)

    @Test
    fun parsesTheLink() {
        assertEquals(M9CallLink.Link("box.a.com", "abc123XY"), ok("m9box://call?host=Box.A.com&token=abc123XY"))
        assertEquals("box.a.com", ok("M9BOX://call?token=abcd&host=box.a.com&x=1")?.host)
        assertEquals("box.a.com", ok("m9box://call/?host=box.a.com&token=abcd")?.host)
    }

    @Test
    fun rejectsWhatIsNotAHintOfOurShape() {
        listOf(
            null, "", "https://call?host=box.a.com&token=abcd", "m9box://other?host=box.a.com&token=abcd",
            "m9box://call", "m9box://call?host=box.a.com", "m9box://call?token=abcd",
            "m9box://call?host=box.a.com&token=abc", // token curto
            "m9box://call?host=box.a.com&token=abcd-efgh", // fora de [a-zA-Z0-9]
            "m9box://call?host=box.a.com&token=" + "a".repeat(33),
            "m9box://call?host=box.a.com/path&token=abcd", "m9box://call?host=box.a.com:8443&token=abcd",
            "m9box://call?host=user@box.a.com&token=abcd", "m9box://call?host=-box.a.com&token=abcd",
            "m9box://call?host=box..a.com&token=abcd", "m9box://call?host=&token=abcd",
            "m9box://call?host=box.a.com&host=box.b.com&token=abcd", // repetido = ambíguo
            "m9box://call/x?host=box.a.com&token=abcd", "m9box://call?host=box.a.com&token=%zz"
        ).forEach { assertNull("deveria rejeitar: $it", M9CallLink.parse(it)) }
    }

    private val meeting = "https://reuniao.m9.network"

    @Test
    fun parsesTheMeetingLinkAsTheSameRequest() {
        val want = M9CallLink.Link("box.cliente.example", "abc123XY")
        assertEquals(want, ok("$meeting/box.cliente.example/call/abc123XY"))
        assertEquals(want, ok("HTTPS://Reuniao.M9.Network/BOX.Cliente.Example/call/abc123XY")) // host em minúsculo
        assertEquals(want, ok("$meeting/box.cliente.example/call/abc123XY/")) // barra final
        assertEquals(want, ok("$meeting/box.cliente.example/call/abc123XY?a=1&token=zzzz#frag")) // query e fragmento ignorados
        assertEquals(want, ok("$meeting/box.cliente.example/call/abc123XY?a=b c|d#x y")) // query inválida também é ignorada
        assertEquals(ok("m9box://call?host=box.cliente.example&token=abc123XY"), ok("$meeting/box.cliente.example/call/abc123XY"))
        assertTrue(M9CallLink.isMeetingUrl("$meeting/qualquer/coisa"))
        assertTrue(!M9CallLink.isMeetingUrl("https://box.cliente.example/call/abcd"))
    }

    @Test
    fun rejectsMeetingLinksOutOfTheContract() {
        listOf(
            "$meeting/box.cliente.example:8443/call/abcd", // porta no host do Box
            "https://reuniao.m9.network:8443/box.cliente.example/call/abcd", // porta no domínio
            "https://user@reuniao.m9.network/box.cliente.example/call/abcd",
            "$meeting/box.cliente.example/call/abc", // token curto
            "$meeting/box.cliente.example/call/abcd-efgh",
            "$meeting/box.cliente.example/call/" + "a".repeat(33),
            "$meeting/box.cliente.example/abcd", // sem /call/
            "$meeting/call/abcd", // sem host do Box
            "$meeting/box.cliente.example/call/abcd/extra",
            "$meeting/-box.cliente.example/call/abcd", "$meeting/box..cliente.example/call/abcd",
            "$meeting/box.cliente.example/index.php/call/abcd",
            "https://reuniao.m9.network.evil.com/box.cliente.example/call/abcd", // outro domínio
            "https://evil.com/box.cliente.example/call/abcd",
            "http://reuniao.m9.network/box.cliente.example/call/abcd" // só https
        ).forEach { assertNull("deveria rejeitar: $it", M9CallLink.parse(it)) }
    }

    private fun acc(name: String, base: String) = M9Account("$name@x", base, name, name, "pw", null)
    private val link = M9CallLink.Link("box.alias.example", "abcd")

    private val seen = M9CallLink.Probe.Seen(Room(true))
    private val none = M9CallLink.Probe.NotFound
    private val down = M9CallLink.Probe.Unreachable

    @Test
    fun theRoomCanStartCallFlagReachesThePick() {
        val a = acc("a", "https://box.alias.example")
        assertEquals(Pick.Open(a, false, true), M9CallLink.resolve(link, listOf(a)) { _, _ -> M9CallLink.Probe.Seen(Room(false, true)) })
        // missing in the answer = false (Room default): no prompt
        assertEquals(Pick.Open(a, false, false), M9CallLink.resolve(link, listOf(a)) { _, _ -> M9CallLink.Probe.Seen(Room(false)) })
    }

    @Test
    fun exactHostWinsEvenIfAnotherAccountSeesTheRoom() {
        val a = acc("a", "https://box.alias.example/")
        val b = acc("b", "https://box.cliente.example")
        val probed = mutableListOf<String>()
        val pick = M9CallLink.resolve(link, listOf(b, a)) { x, _ -> probed += x.userId; seen }
        assertEquals(Pick.Open(a, true), pick)
        assertEquals(listOf("a"), probed) // never asked the others
    }

    @Test
    fun exactHostThatAnswersNotFoundIsNotFoundAndNeverOpensTheChat() {
        val a = acc("a", "https://box.alias.example")
        assertEquals(Pick.NotFound, M9CallLink.resolve(link, listOf(a)) { _, _ -> none })
        // another account that does see the room is still preferred over the not found of the first exact one
        val a2 = acc("a2", "https://box.alias.example")
        assertEquals(Pick.Open(a2, true), M9CallLink.resolve(link, listOf(a, a2)) { x, _ -> if (x === a) none else seen })
    }

    @Test
    fun exactHostUnreachableIsUnreachableNotNotFound() {
        val a = acc("a", "https://box.alias.example")
        assertEquals(Pick.Unreachable, M9CallLink.resolve(link, listOf(a)) { _, _ -> down })
        val a2 = acc("a2", "https://box.alias.example")
        assertEquals(Pick.Unreachable, M9CallLink.resolve(link, listOf(a, a2)) { x, _ -> if (x === a) none else down })
    }

    @Test
    fun aliasProbesEachAccountOwnServerAndTheFirstThatSeesTheRoomWins() {
        val a = acc("a", "https://box.other.com")
        val b = acc("b", "https://box.cliente.example")
        val c = acc("c", "https://box.third.com")
        val probed = mutableListOf<String>()
        val pick = M9CallLink.resolve(link, listOf(a, b, c)) { x, _ ->
            probed += x.userId
            if (x.userId == "b") M9CallLink.Probe.Seen(Room(false)) else none
        }
        assertEquals(Pick.Open(b, false), pick)
        assertEquals(listOf("a", "b"), probed)
    }

    @Test
    fun aliasWithServersAnsweringNoRoomIsNoAccountAndNeverTheLinkHost() {
        val all = listOf(acc("a", "https://box.other.com"), acc("b", "https://box.cliente.example"))
        val probed = mutableListOf<String>()
        assertEquals(Pick.NoAccount, M9CallLink.resolve(link, all) { x, _ -> probed += x.baseUrl; none })
        assertEquals(2, probed.size)
        assertTrue(probed.none { "alias" in it })
    }

    @Test
    fun noAccountAtAllIsNoAccountWithoutAnyProbe() {
        var calls = 0
        assertEquals(Pick.NoAccount, M9CallLink.resolve(link, emptyList()) { _, _ -> calls++; seen })
        assertEquals(0, calls)
    }

    @Test
    fun aliasWithEveryServerDownIsUnreachableAndOneDownAmongNotFoundsStillIs() {
        val all = listOf(acc("a", "https://box.other.com"), acc("b", "https://box.cliente.example"))
        assertEquals(Pick.Unreachable, M9CallLink.resolve(link, all) { _, _ -> down })
        assertEquals(Pick.Unreachable, M9CallLink.resolve(link, all) { x, _ -> if (x.userId == "a") none else down })
        // a later account that sees the room wins over an earlier unreachable one
        assertEquals(Pick.Open(all[1], true), M9CallLink.resolve(link, all) { x, _ -> if (x.userId == "a") down else seen })
    }

    @Test
    fun aliasProbeIsCappedAtEightAccounts() {
        val all = (1..12).map { acc("u$it", "https://box$it.other.com") }
        var calls = 0
        assertEquals(Pick.NoAccount, M9CallLink.resolve(link, all) { _, _ -> calls++; none })
        assertEquals(8, calls)
        // the 9th account is never reached, even if it would see the room
        assertEquals(Pick.NoAccount, M9CallLink.resolve(link, all) { x, _ -> if (x.userId == "u9") seen else none })
    }

    @Test
    fun wallTimeIsBoundedAndEachProbeGetsOnlyWhatIsLeft() {
        val all = (1..8).map { acc("u$it", "https://box$it.other.com") }
        var now = 0L
        val granted = mutableListOf<Int>()
        // every probe burns all of its timeout
        val pick = M9CallLink.resolve(link, all, { now }) { _, ms -> granted += ms; now += ms; down }
        assertEquals(Pick.Unreachable, pick)
        assertEquals(listOf(4000, 4000, 2000), granted) // 10 s budget: the 4th account is never asked
        assertTrue(now <= M9CallLink.BUDGET_MS)
    }

    @Test
    fun hostLookalikesDoNotCountAsExact() {
        val evil = acc("e", "https://box.alias.example.evil.com")
        assertEquals(null, M9CallLink.hostOf("not a url"))
        assertEquals(Pick.NoAccount, M9CallLink.resolve(link, listOf(evil)) { _, _ -> none })
    }

    @Test
    fun aStalledProbeIsCutAtTheHardDeadline() {
        val link = M9CallLink.Link("box.x.com", "abcd1234")
        val t0 = System.currentTimeMillis()
        val pick = M9CallLink.resolveWithin(link, listOf(acc("a", "https://box.x.com")), 400) { _, _ -> Thread.sleep(5_000); M9CallLink.Probe.NotFound }
        assertEquals(Pick.Unreachable, pick)
        assertTrue(System.currentTimeMillis() - t0 < 2_000)
    }

    @Test
    fun resolveWithinPassesTheNormalAnswerThrough() {
        val link = M9CallLink.Link("box.x.com", "abcd1234")
        val pick = M9CallLink.resolveWithin(link, listOf(acc("a", "https://box.x.com"))) { _, _ -> M9CallLink.Probe.Seen(Room(false)) }
        assertTrue(pick is Pick.Open)
    }
}
