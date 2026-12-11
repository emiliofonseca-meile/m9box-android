/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M9VideoCapsTest {
    @Test
    fun wifiKeepsTheOldCapture() {
        val land = M9VideoCaps.forNetwork(cellular = false, portrait = false)
        assertEquals(Triple(1280, 720, 30), Triple(land.width, land.height, land.fps))
        val port = M9VideoCaps.forNetwork(cellular = false, portrait = true)
        assertEquals(Triple(640, 480, 30), Triple(port.width, port.height, port.fps))
    }

    @Test
    fun cellularCapturesSmallerAndSlower() {
        val land = M9VideoCaps.forNetwork(cellular = true, portrait = false)
        assertEquals(Triple(960, 540, 24), Triple(land.width, land.height, land.fps))
        val port = M9VideoCaps.forNetwork(cellular = true, portrait = true)
        assertEquals(Triple(640, 480, 24), Triple(port.width, port.height, port.fps))
    }

    @Test
    fun capsAreBoundedAndCellularIsLower() {
        for (portrait in listOf(true, false)) {
            val w = M9VideoCaps.forNetwork(false, portrait).maxBitrateBps
            val c = M9VideoCaps.forNetwork(true, portrait).maxBitrateBps
            assertTrue(c < w)
            assertTrue(w in 500_000..1_500_000)
        }
        assertEquals(M9VideoCaps.forNetwork(false, false).maxBitrateBps, M9VideoCaps.senderCap(false))
        assertEquals(M9VideoCaps.forNetwork(true, false).maxBitrateBps, M9VideoCaps.senderCap(true))
    }
}
