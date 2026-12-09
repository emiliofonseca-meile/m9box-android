/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

/**
 * M9: the account a call screen runs as. A call answered from a notification of account B must not run as the
 * Talk's current user (A): the intent names the Talk user row, and a named row that is gone means no call.
 */
object M9CallUser {
    /** [internalUserId] 0 = the intent names nobody (old path): the current user. A named, missing row = null. */
    fun <T : Any> resolve(internalUserId: Long, byId: (Long) -> T?, current: () -> T?): T? =
        if (internalUserId != 0L) byId(internalUserId) else current()
}
