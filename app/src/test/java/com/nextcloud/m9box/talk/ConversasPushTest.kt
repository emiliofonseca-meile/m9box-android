/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.talk

import com.nextcloud.m9box.talk.ConversasPush.Route
import android.app.Notification
import android.app.NotificationManager
import android.os.Bundle
import android.service.notification.StatusBarNotification
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversasPushTest {
    private fun route(
        app: String? = "spreed",
        type: String? = "chat",
        delete: Boolean = false,
        deleteAll: Boolean = false,
        deleteMultiple: Boolean = false,
        nativeEnabled: Boolean = true
    ) = ConversasPush.route(app, type, delete, deleteAll, deleteMultiple, nativeEnabled)

    @Test
    fun chatGoesToTheConversasPresentation() = assertEquals(Route.PRESENT, route())

    @Test
    fun otherSpreedTypesToo() {
        listOf("room", "reminder", "recording", "remote_talk_share").forEach {
            assertEquals(it, Route.PRESENT, route(type = it))
        }
    }

    @Test
    fun callGoesToThePresentationWhichRingsOrOnlyNotifiesByTheCallKey() {
        // the web ring (IncomingCall) is gone: with the call key off the presentation shows a plain notice
        assertEquals(Route.PRESENT, route(type = "call"))
        // without the Conversas there is no call screen at all: the push is not a call path
        assertEquals(Route.TODAYS_PATH, route(type = "call", nativeEnabled = false))
    }

    @Test
    fun ringsFromThePushOnlyForARingingCallWithCallsOnAndConversas() {
        val call = """{"app":"spreed","type":"call","id":"tok","nid":7}"""
        assertTrue(ConversasPush.shouldRingNow("spreed", call, callsEnabled = true, conversasAvailable = true))
        // calls off: the queued path shows the plain notice; no stored Conversas: the queued path probes
        assertFalse(ConversasPush.shouldRingNow("spreed", call, callsEnabled = false, conversasAvailable = true))
        assertFalse(ConversasPush.shouldRingNow("spreed", call, callsEnabled = true, conversasAvailable = false))
        assertFalse(ConversasPush.shouldRingNow("files", call, callsEnabled = true, conversasAvailable = true))
        assertFalse(ConversasPush.shouldRingNow(null, call, callsEnabled = true, conversasAvailable = true))
        val chat = """{"app":"spreed","type":"chat","id":"tok","nid":7}"""
        assertFalse(ConversasPush.shouldRingNow("spreed", chat, callsEnabled = true, conversasAvailable = true))
        val delete = """{"app":"spreed","type":"call","delete":true,"nid":7}"""
        assertFalse(ConversasPush.shouldRingNow("spreed", delete, callsEnabled = true, conversasAvailable = true))
    }

    @Test
    fun deletesAreCancelsNotPresentations() {
        assertEquals(Route.CANCEL, route(delete = true))
        assertEquals(Route.CANCEL, route(deleteAll = true))
        assertEquals(Route.CANCEL, route(deleteMultiple = true))
        assertEquals(Route.CANCEL, route(type = "call", delete = true))
        // the real delete pushes have no app and no type
        assertEquals(Route.CANCEL, route(app = null, type = null, delete = true))
        assertEquals(Route.CANCEL, route(app = null, type = null, deleteAll = true))
        assertEquals(Route.CANCEL, route(app = null, type = null, deleteMultiple = true))
    }

    @Test
    fun conversasOffMeansTodaysPathAndNotAppSpreedNeverGoesThere() {
        assertEquals(Route.TODAYS_PATH, route(nativeEnabled = false))
        assertEquals(Route.TODAYS_PATH, route(app = "deck"))
        assertEquals(Route.TODAYS_PATH, route(app = null, type = null))
        assertEquals(Route.CANCEL, route(app = "deck", delete = true))
    }

    // payload shapes of the push the notifications app sends for spreed (id = conversation token, nid = server id)
    @Test
    fun deleteMultiplePayload() {
        val f = ConversasPush.flags("""{"nids":[11,12,13],"delete-multiple":true}""")
        assertTrue(f.deleteMultiple)
        assertEquals(listOf(11L, 12L, 13L), f.nids)
    }

    @Test
    fun plainChatPayloadHasNoDeleteFlags() {
        val f = ConversasPush.flags(
            """{"nid":42,"app":"spreed","subject":"Ana: oi","type":"chat","id":"abc123"}"""
        )
        assertFalse(f.deleteMultiple)
        assertTrue(f.nids.isEmpty())
    }

    @Test
    fun garbageIsNotADeleteMultiple() {
        assertFalse(ConversasPush.flags("not json").deleteMultiple)
    }

    @Test
    fun accountFilterOnTheNotificationExtra() {
        assertTrue(AccountNotifications.belongs("a@x.com", "a@x.com"))
        assertFalse(AccountNotifications.belongs("b@x.com", "a@x.com"))
        // an unmarked notification is no account's: another account's Talk notification must survive
        assertFalse(AccountNotifications.belongs(null, "a@x.com"))
        assertFalse(AccountNotifications.belongs("", "a@x.com"))
    }

    // the floor ring is posted under id = nid with the account extra: the server's delete push removes it
    private fun ringFor(id: Int, account: String?): Pair<NotificationManager, StatusBarNotification> {
        val extras = mockk<Bundle> { every { getString(ConversasPush.EXTRA_ACCOUNT) } returns account }
        val note = Notification().also { it.extras = extras }
        val sbn = mockk<StatusBarNotification> {
            every { this@mockk.id } returns id
            every { notification } returns note
        }
        val nm = mockk<NotificationManager>(relaxed = true) { every { activeNotifications } returns arrayOf(sbn) }
        return nm to sbn
    }

    @Test
    fun deletePushCancelsTheFloorRingOfTheAccount() {
        val (nm, _) = ringFor(77, "a@x.com")
        AccountNotifications.cancel(nm, "a@x.com", 77)
        verify { nm.cancel(77) }
    }

    @Test
    fun deletePushNeverCancelsAnotherAccountsRing() {
        val (nm, _) = ringFor(77, "b@x.com")
        AccountNotifications.cancel(nm, "a@x.com", 77)
        verify(exactly = 0) { nm.cancel(77) }
    }
}
