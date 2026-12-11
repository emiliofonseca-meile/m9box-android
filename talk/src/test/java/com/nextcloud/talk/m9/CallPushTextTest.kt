/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallPushTextTest {
    @Test
    fun callRings() = assertTrue(CallPushText.isRinging("""{"app":"spreed","type":"call","id":"abc","nid":5}"""))

    @Test
    fun chatDoesNot() = assertFalse(CallPushText.isRinging("""{"app":"spreed","type":"chat","id":"abc"}"""))

    @Test
    fun deletesDoNot() {
        assertFalse(CallPushText.isRinging("""{"type":"call","delete":true}"""))
        assertFalse(CallPushText.isRinging("""{"type":"call","delete-all":true}"""))
        assertFalse(CallPushText.isRinging("""{"type":"call","delete-multiple":true}"""))
    }
}
