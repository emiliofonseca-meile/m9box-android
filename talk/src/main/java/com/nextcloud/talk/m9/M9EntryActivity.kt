/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.app.Activity
import android.os.Bundle

/**
 * M9: target of every notification tap. Upstream's MainActivity (removed here) set the user active and opened the
 * chat; this does the same through the host, so the account bridge (and the plan gate) always runs first.
 */
class M9EntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // off the main thread: the host may probe the plan gate over the network and opens the Talk database
        val source = intent
        Thread {
            runCatching { M9Host.openFromNotification(this, source) }
            runOnUiThread { finish() }
        }.start()
    }
}
