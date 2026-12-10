/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.activities

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallJoinFailureTest {
    @Test
    fun firstEntryFailureLeavesAtOnce() {
        assertTrue(CallActivity.shouldLeaveOnJoinFailure(joinedOnce = false, consecutiveFailures = 1))
    }

    @Test
    fun ringingCallSurvivesTransientErrors() {
        assertFalse(CallActivity.shouldLeaveOnJoinFailure(joinedOnce = true, consecutiveFailures = 1))
        assertFalse(CallActivity.shouldLeaveOnJoinFailure(joinedOnce = true, consecutiveFailures = 2))
    }

    @Test
    fun reconnectThatNeverComesBackLeavesWithTheAlert() {
        assertTrue(CallActivity.shouldLeaveOnJoinFailure(joinedOnce = true, consecutiveFailures = 3))
    }
}
