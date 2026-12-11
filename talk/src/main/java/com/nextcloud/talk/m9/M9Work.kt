/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.content.Context
import androidx.work.Data
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import com.nextcloud.talk.data.user.model.User
import com.nextcloud.talk.users.UserManager
import com.nextcloud.talk.utils.bundle.BundleKeys.KEY_INTERNAL_USER_ID
import com.nextcloud.talk.utils.bundle.BundleKeys.KEY_NOTIFICATION_USER_ID

/**
 * M9: every WorkManager job that acts for one Talk account carries this tag, so removing the account cancels what is
 * still queued (a send, a read marker, a catch-up) instead of letting it run against another account.
 */
object M9Work {
    fun tag(talkUserId: Long) = "m9-talk-user-$talkUserId"

    fun cancelAll(context: Context, talkUserId: Long) {
        val wm = WorkManager.getInstance(context)
        wm.cancelAllWorkByTag(tag(talkUserId))
        // finished jobs keep their input (push text) in the WorkManager database until pruned
        wm.pruneWork()
    }
}

/**
 * Tags the job with the account in its input [data]: KEY_INTERNAL_USER_ID, or KEY_NOTIFICATION_USER_ID for the
 * push worker (which gets its account under that key).
 */
fun OneTimeWorkRequest.Builder.forAccountOf(data: Data): OneTimeWorkRequest.Builder =
    addTag(M9Work.tag(accountIdOfData(data)))

fun accountIdOfData(data: Data): Long =
    data.getLong(KEY_INTERNAL_USER_ID, -1L).takeIf { it >= 0 } ?: data.getLong(KEY_NOTIFICATION_USER_ID, -1L)

/** Tags the job with the account of a conversation id (`<talk user id>@<token>`, as the upload queue uses). */
fun OneTimeWorkRequest.Builder.forConversation(internalConversationId: String): OneTimeWorkRequest.Builder =
    addTag(M9Work.tag(internalConversationId.substringBefore('@').toLongOrNull() ?: -1L))

/** M9: the id in a conversation id (`<talk user id>@<token>`), null when absent or malformed. */
fun accountIdOfConversation(internalConversationId: String?): Long? =
    internalConversationId?.substringBefore('@')?.toLongOrNull()?.takeIf { it >= 0 }

/**
 * M9: the account a queued job was enqueued for, never "whoever is current when it runs". Null when the id is
 * missing or the account is gone: the job must then fail without sending anything.
 */
fun <T : Any> accountForJob(id: Long?, lookup: (Long) -> T?): T? = id?.takeIf { it >= 0 }?.let(lookup)

fun UserManager.userForJob(id: Long?): User? = accountForJob(id) { getUserWithInternalId(it).blockingGet() }
