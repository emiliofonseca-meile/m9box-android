/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

/** Reads just enough of a cleartext push to know it is a call ring, without the parser that may be what failed. */
object CallPushText {
    private val CALL = Regex("\"type\"\\s*:\\s*\"call\"")
    private val DELETE = Regex("\"delete(-all|-multiple)?\"\\s*:\\s*true")

    fun isRinging(raw: String): Boolean = CALL.containsMatchIn(raw) && !DELETE.containsMatchIn(raw)
}
