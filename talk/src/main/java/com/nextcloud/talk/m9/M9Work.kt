/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.content.Context
import androidx.work.Data
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import com.nextcloud.talk.utils.bundle.BundleKeys.KEY_INTERNAL_USER_ID

/**
 * M9: every WorkManager job that acts for one Talk account carries this tag, so removing the account cancels what is
 * still queued (a send, a read marker, a catch-up) instead of letting it run against another account.
 */
object M9Work {
    fun tag(talkUserId: Long) = "m9-talk-user-$talkUserId"

    fun cancelAll(context: Context, talkUserId: Long) {
        WorkManager.getInstance(context).cancelAllWorkByTag(tag(talkUserId))
    }
}

/** Tags the job with the account in its input [data] (KEY_INTERNAL_USER_ID). */
fun OneTimeWorkRequest.Builder.forAccountOf(data: Data): OneTimeWorkRequest.Builder =
    addTag(M9Work.tag(data.getLong(KEY_INTERNAL_USER_ID, -1L)))

/** Tags the job with the account of a conversation id (`<talk user id>@<token>`, as the upload queue uses). */
fun OneTimeWorkRequest.Builder.forConversation(internalConversationId: String): OneTimeWorkRequest.Builder =
    addTag(M9Work.tag(internalConversationId.substringBefore('@').toLongOrNull() ?: -1L))
