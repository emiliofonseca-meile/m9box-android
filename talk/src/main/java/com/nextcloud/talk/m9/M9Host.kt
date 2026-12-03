/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.app.Activity
import android.app.Application

/**
 * M9: what the Talk code needs from the app that hosts it (the M9 Box app). The app fills it in
 * [com.nextcloud.talk.application.NextcloudTalkApplication] bootstrap time; the Talk code never imports
 * the app's classes.
 */
object M9Host {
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
     * Native call (CallActivity) on? The host reads talk_native_calls_enabled. Off, every "call" entry point opens the
     * call page the app already had (WebView) through [openCallInWebView] and no call screen of this module starts.
     */
    @Volatile
    var nativeCalls: Boolean = false

    /** Opens the conversation [roomToken] of [accountName] on the web call page (the app's WebView). */
    @Volatile
    var openCallInWebView: (Activity, String?, String) -> Unit = { _, _, _ -> }

    /** Conversation open and on screen right now (chat resumed): the push for it is not shown. */
    @Volatile
    var visibleChat: VisibleChat? = null
}

/** [talkUserId] is the row id in the Talk's own users table, [token] the conversation. */
data class VisibleChat(val talkUserId: Long, val token: String)
