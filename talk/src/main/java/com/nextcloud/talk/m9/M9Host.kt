/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.app.Activity
import android.app.Application
import android.content.Context

/**
 * M9: what the Talk code needs from the app that hosts it (the M9 Box app). The app fills it in
 * [com.nextcloud.talk.application.NextcloudTalkApplication] bootstrap time; the Talk code never imports
 * the app's classes.
 */
object M9Host {
    /** Domain of the meeting links https://reuniao.m9.network/<box host>/call/<token> (opened by the app, never a browser). */
    const val MEETING_HOST = "reuniao.m9.network"

    // Same shape as the App Links filter (pathPattern "/.*/call/.*": one segment before /call/); the app validates the rest
    private val MEETING_PATH = Regex("^/[^/]*/call/.*$")

    /** A link the app's meeting link filter resolves; anything else on that domain is left to the normal handling. */
    fun isMeetingLink(scheme: String?, host: String?, path: String?): Boolean =
        "https".equals(scheme, true) && MEETING_HOST.equals(host, true) && MEETING_PATH.matches(path ?: "")

    /** The host application, set once by the app in Application.onCreate (cheap: nothing is built yet). */
    @Volatile
    var application: Application? = null

    /** Application id of the host app (upstream read BuildConfig.APPLICATION_ID of its own app module). */
    val applicationId: String
        get() = application!!.packageName

    /** Version name shown to the server in the User-Agent. Set by the app; "M9" when it did not. */
    @Volatile
    var versionName: String = "0"

    /**
     * The account has a problem the Talk cannot fix (password revoked, server too old, error loading).
     * Upstream offered "add account" / "re-authorize" / "remove account" here; in M9 Box the account lives
     * in the app, so the Talk screen closes and the app takes over.
     */
    @Volatile
    var onAccountProblem: (Activity) -> Unit = { it.finish() }

    /** Account name (user@host) the app is on right now; the app fills it in. Talk screens follow it. */
    @Volatile
    var currentAccountName: () -> String? = { null }

    /** Account the Talk was last opened for (set by the bridge); a screen opened for another account closes. */
    @Volatile
    var activeAccountName: String? = null

    /**
     * Native call (CallActivity) on? The host reads talk_native_calls_enabled. Off, the app shows no call button at all
     * (chat, list, banner) and a call push only opens the conversation. There is no web call page: a call is always
     * the native CallActivity.
     */
    @Volatile
    var nativeCalls: Boolean = false

    /**
     * A notification of the Talk was tapped ([M9EntryActivity]): the host resolves the account (KEY_INTERNAL_USER_ID),
     * applies the plan gate, makes it the app's and the Talk's current one, and opens the chat or the list. It must
     * always end by starting a screen or showing why not; the entry activity finishes right after the call.
     */
    @Volatile
    var openFromNotification: (Activity, android.content.Intent) -> Unit = { _, _ -> }

    /** Extra every Talk notification carries with the app account name: the app cancels notifications per account. */
    const val NOTIFICATION_ACCOUNT_EXTRA = "m9_account"

    /** The app account name (user@host) of a Talk user (login name, base url), or null if the app no longer has it. */
    @Volatile
    var accountNameOf: (String?, String?) -> String? = { _, _ -> null }

    /** Input key of the push worker: app account name (user@host) the push was handed over for. */
    const val PUSH_ACCOUNT_KEY = "m9_push_account"

    /**
     * Input key of the push worker: the host already rang this call from the push (notification id = the push nid).
     * The worker then only follows the call and never rings it again.
     */
    const val FLOOR_RANG_KEY = "m9_floor_rang"

    /**
     * The push worker could not ring a call push (any throw or early failure): the host rings it natively from the
     * push alone (account name, cleartext push json). Never throws.
     */
    @Volatile
    var onCallPushFailed: (Context, String, String) -> Unit = { _, _, _ -> }

    /** Is the app (any screen) in the foreground? False once it went to the background. */
    fun appInForeground(): Boolean =
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState
            .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)

    /** Conversation open and on screen right now (chat resumed): the push for it is not shown. */
    @Volatile
    var visibleChat: VisibleChat? = null
}

/** [talkUserId] is the row id in the Talk's own users table, [token] the conversation. */
data class VisibleChat(val talkUserId: Long, val token: String)
