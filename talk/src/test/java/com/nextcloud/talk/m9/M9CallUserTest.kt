/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class M9CallUserTest {
    private val rows = mapOf(1L to "A", 2L to "B")

    @Test
    fun namedUserWinsOverTheCurrentOne() {
        assertEquals("B", M9CallUser.resolve(2L, { rows[it] }, { "A" }))
    }

    @Test
    fun namedUserGoneMeansNoCallNotTheCurrentUser() {
        assertNull(M9CallUser.resolve(9L, { rows[it] }, { "A" }))
    }

    @Test
    fun noNamedUserFallsBackToTheCurrentOne() {
        assertEquals("A", M9CallUser.resolve(0L, { rows[it] }, { "A" }))
    }
}
