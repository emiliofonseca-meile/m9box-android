/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M9LinkJoinTest {
    @Test
    fun noCallNeverJoins() {
        assertFalse(M9LinkJoin.canAutoJoin(false, 0, 0))
        assertFalse(M9LinkJoin.canAutoJoin(null, 0, 0))
    }

    @Test
    fun consentNotRequiredJoins() = assertTrue(M9LinkJoin.canAutoJoin(true, 0, 0))

    @Test
    fun consentRequiredEverywhereNeverJoins() {
        assertFalse(M9LinkJoin.canAutoJoin(true, 1, 0))
        assertFalse(M9LinkJoin.canAutoJoin(true, 1, 1))
    }

    @Test
    fun consentPerRoomFollowsTheRoom() {
        assertTrue(M9LinkJoin.canAutoJoin(true, 2, 0))
        assertFalse(M9LinkJoin.canAutoJoin(true, 2, 1))
    }

    @Test
    fun unknownConsentTypeIsTreatedAsRequired() = assertFalse(M9LinkJoin.canAutoJoin(true, 7, 0))
}
