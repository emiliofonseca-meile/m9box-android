/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Binds the sync-account authenticator so the OS recognizes the account type.
 */
package com.nextcloud.m9box.sync.account

import android.app.Service
import android.content.Intent
import android.os.IBinder

class M9BoxSyncAuthenticatorService : Service() {
    private val authenticator by lazy { M9BoxSyncAuthenticator(this) }
    override fun onBind(intent: Intent?): IBinder = authenticator.iBinder
}
