/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.talk

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import com.owncloud.android.R

/**
 * Alvo do link m9box://call?host=..&token=.. e do link https://reuniao.m9.network/<host>/call/<token> (App Link;
 * Chrome intent://, outros apps, adb). Sem tela: valida, acha a conta,
 * abre a conversa nativa (ou entra na chamada em andamento) e fecha. Fora da thread principal: consulta a rede.
 */
class M9LinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // restored after process death: the link already ran (or died with the process); never run it a second time
        if (savedInstanceState != null) {
            finish()
            return
        }
        val raw = intent?.dataString
        Thread {
            val message = runCatching { ConversasNative.openCallLink(this, raw) }.getOrDefault(R.string.m9box_talk_open_failed)
            // a toast would be killed here: with no screen of the app up, Android drops it. A dialog keeps the screen.
            runOnUiThread {
                if (message == null || isFinishing || isDestroyed) {
                    finish()
                } else {
                    AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setMessage(message)
                        .setPositiveButton(android.R.string.ok, null)
                        .setOnDismissListener { finish() }
                        .show()
                }
            }
        }.start()
    }
}
