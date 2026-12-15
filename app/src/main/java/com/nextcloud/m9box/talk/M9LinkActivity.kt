/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.talk

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import com.owncloud.android.R

/**
 * Alvo do link m9box://call?host=..&token=.. e do link https://reuniao.m9.network/<host>/call/<token> (App Link;
 * Chrome intent://, outros apps, adb). Sem tela: valida, acha a conta,
 * abre a conversa nativa (ou entra na chamada em andamento) e fecha. Fora da thread principal: consulta a rede.
 */
class M9LinkActivity : Activity() {
    private var running = false
    private var pending: String? = null
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // restored after process death: the link already ran (or died with the process); never run it a second time
        if (savedInstanceState != null) {
            finish()
            return
        }
        run(intent?.dataString)
    }

    // The link tapped again while this one is still up (its error on screen) reuses this task and lands here: run it
    // again instead of swallowing it. A link that comes during a lookup waits for it and runs next.
    // ponytail: after finish() a run that fails has no screen left for its error; the user taps again.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (running) {
            pending = intent.dataString
            return
        }
        setIntent(intent)
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        dialog = null
        run(intent.dataString)
    }

    private fun run(raw: String?) {
        running = true
        Thread {
            val message = runCatching { ConversasNative.openCallLink(this, raw) }.getOrDefault(R.string.m9box_talk_open_failed)
            // a toast would be killed here: with no screen of the app up, Android drops it. A dialog keeps the screen.
            runOnUiThread {
                running = false
                val next = pending
                pending = null
                if (next != null && next != raw && !isDestroyed) {
                    run(next)
                } else if (message == null || isFinishing || isDestroyed) {
                    finish()
                } else {
                    dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setMessage(message)
                        .setPositiveButton(android.R.string.ok, null)
                        .setOnDismissListener { finish() }
                        .show()
                }
            }
        }.start()
    }
}
