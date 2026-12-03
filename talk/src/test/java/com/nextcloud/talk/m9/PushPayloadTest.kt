/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import com.bluelinelabs.logansquare.LoganSquare
import com.nextcloud.talk.models.json.push.DecryptedPushMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The push the app hands over (the decrypted subject, as the notifications app sends it for the spreed app) must parse
 * with the Talk's own model, since the presentation reads it with LoganSquare.
 */
class PushPayloadTest {
    private fun parse(json: String): DecryptedPushMessage = LoganSquare.parse(json, DecryptedPushMessage::class.java)

    @Test
    fun chatPush() {
        val m = parse("""{"nid":42,"app":"spreed","subject":"Ana: oi","type":"chat","id":"abc123"}""")
        assertEquals("spreed", m.app)
        assertEquals("chat", m.type)
        assertEquals("abc123", m.id)
        assertEquals(42L, m.notificationId)
        assertFalse(m.delete)
        assertFalse(m.deleteAll)
        assertFalse(m.deleteMultiple)
    }

    @Test
    fun deletePush() {
        val m = parse("""{"nid":42,"delete":true}""")
        assertTrue(m.delete)
        assertEquals(42L, m.notificationId)
    }

    @Test
    fun deleteAllPush() = assertTrue(parse("""{"delete-all":true}""").deleteAll)

    @Test
    fun deleteMultiplePush() {
        val m = parse("""{"nids":[11,12,13],"delete-multiple":true}""")
        assertTrue(m.deleteMultiple)
        assertEquals(listOf(11L, 12L, 13L), m.notificationIds)
    }

    @Test
    fun callPush() {
        val m = parse("""{"nid":7,"app":"spreed","subject":"Ana está chamando","type":"call","id":"abc123"}""")
        assertEquals("call", m.type)
    }
}
