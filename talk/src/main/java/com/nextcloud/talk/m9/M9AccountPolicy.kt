/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

/** A row of the Talk's `users` table, as far as the account decisions need it. */
data class TalkUserRef(val id: Long, val loginName: String?, val baseUrl: String?)

/**
 * M9: the pure decisions of the account bridge (design section 3), apart from Room, Rx and Android so a JVM test
 * can pin them. The host app owns the accounts; the Talk only follows.
 */
object M9AccountPolicy {
    /** Ids of the Talk users whose account the app no longer has: all their data goes. */
    fun staleUsers(talkUsers: List<TalkUserRef>, appAccounts: List<M9Account>): List<Long> {
        val keep = appAccounts.map { it.loginName to it.normalizedBaseUrl }.toSet()
        return talkUsers.filter { (it.loginName to it.baseUrl?.trim()?.trimEnd('/')) !in keep }.map { it.id }
    }

    /**
     * The caches that carry no account in their key (shared attachments, video thumbnails, HTTP and image caches) must
     * not survive a change of account: the files of one account would show up in the other.
     */
    fun mustWipeSharedCaches(previouslyActive: TalkUserRef?, next: M9Account): Boolean =
        previouslyActive != null &&
            (previouslyActive.loginName to previouslyActive.baseUrl?.trim()?.trimEnd('/')) !=
            (next.loginName to next.normalizedBaseUrl)

    /** A Talk screen that was opened for [openedFor] stays only while the app is still on that account. */
    fun screenStillValid(openedFor: String?, appCurrent: String?): Boolean = openedFor == null || openedFor == appCurrent
}
