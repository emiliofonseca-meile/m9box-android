/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.talk

import android.app.Activity
import android.os.Bundle

/**
 * Alvo do link m9box://call?host=..&token=.. (Chrome intent://, outros apps, adb). Sem tela: valida, acha a conta,
 * abre a conversa nativa (ou entra na chamada em andamento) e fecha. Fora da thread principal: consulta a rede.
 */
class M9LinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val raw = intent?.dataString
        Thread {
            runCatching { ConversasNative.openCallLink(this, raw) }
            runOnUiThread { finish() }
        }.start()
    }
}
