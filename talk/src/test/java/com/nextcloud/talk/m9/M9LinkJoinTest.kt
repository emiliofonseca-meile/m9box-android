/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import org.junit.Assert.assertEquals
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

    private fun decide(hasCall: Boolean?, canStart: Boolean = true, inCall: Boolean = false, native: Boolean = true, consent: Int = 0, room: Int = 0) =
        M9LinkJoin.decide(hasCall, canStart, inCall, native, consent, room)

    @Test
    fun noCallAndAllowedAsksToStart() = assertEquals(M9LinkJoin.Decision.ASK_TO_START, decide(false))

    @Test
    fun callGoingJoinsEvenWithoutStartPermission() = assertEquals(M9LinkJoin.Decision.AUTO_JOIN, decide(true, canStart = false))

    @Test
    fun noPromptWhenNotAllowedOrUnknownOrBusyOrCallsOff() {
        assertEquals(M9LinkJoin.Decision.NOTHING, decide(false, canStart = false))
        assertEquals(M9LinkJoin.Decision.NOTHING, decide(null))
        assertEquals(M9LinkJoin.Decision.NOTHING, decide(false, inCall = true))
        assertEquals(M9LinkJoin.Decision.NOTHING, decide(false, native = false))
        assertEquals(M9LinkJoin.Decision.NOTHING, decide(true, native = false))
    }

    @Test
    fun noPromptWhenRecordingConsentIsRequired() {
        assertEquals(M9LinkJoin.Decision.NOTHING, decide(false, consent = 1))
        assertEquals(M9LinkJoin.Decision.NOTHING, decide(false, consent = 2, room = 1))
        assertEquals(M9LinkJoin.Decision.ASK_TO_START, decide(false, consent = 2, room = 0))
    }

    @Test
    fun unknownConsentTypeIsTreatedAsRequired() = assertFalse(M9LinkJoin.canAutoJoin(true, 7, 0))
}
