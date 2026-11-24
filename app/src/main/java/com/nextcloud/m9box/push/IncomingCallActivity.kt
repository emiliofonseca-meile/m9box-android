/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Tela de chamada recebida: aparece por cima da tela bloqueada (full-screen intent) com o nome de
 * quem liga e os botões Atender e Recusar. Fecha sozinha quando a notificação some (recusada,
 * atendida em outro aparelho, fim da chamada ou tempo esgotado).
 */
package com.nextcloud.m9box.push

import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationManagerCompat
import com.owncloud.android.R

class IncomingCallActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var nid = 0

    private val watch = object : Runnable {
        override fun run() {
            val active = getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == nid }
            if (active) handler.postDelayed(this, 1000) else finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        nid = intent.getIntExtra(IncomingCall.EXTRA_NID, 0)
        val account = intent.getStringExtra(IncomingCall.EXTRA_ACCOUNT)
        val joinUrl = intent.getStringExtra(IncomingCall.EXTRA_JOIN_URL)
        if (nid == 0 || account == null || joinUrl == null) {
            finish()
            return
        }

        fun label(text: CharSequence, size: Float) = TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        fun button(textRes: Int, color: Int, onClick: () -> Unit) = Button(this).apply {
            setText(textRes)
            setTextColor(Color.WHITE)
            setBackgroundColor(color)
            setOnClickListener { onClick() }
        }

        val caller = intent.getStringExtra(IncomingCall.EXTRA_CALLER).orEmpty()
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(24, 0, 24, 0) }
            addView(button(R.string.call_decline, Color.rgb(0xD3, 0x2F, 0x2F)) { decline() }, lp)
            addView(button(R.string.call_answer, Color.rgb(0x2E, 0x7D, 0x32)) { answer(account, joinUrl) }, lp)
        }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.rgb(0x10, 0x18, 0x28))
                setPadding(48, 48, 48, 48)
                addView(label(getString(R.string.call_incoming), 16f))
                addView(label(caller.ifEmpty { getString(R.string.call_unknown_caller) }, 30f))
                addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 96 })
            }
        )
        handler.post(watch)
        handler.postDelayed({ finish() }, CallPush.TIMEOUT_MS)
    }

    private fun decline() {
        NotificationManagerCompat.from(this).cancel(nid)
        finish()
    }

    // Na tela bloqueada, pede o desbloqueio antes de abrir a conversa. Desbloqueada, abre direto: o
    // pedido de desbloqueio sem bloqueio ativo não chama callback nenhum e o Atender ficava mudo.
    private fun answer(account: String, joinUrl: String) {
        val open = {
            startActivity(IncomingCall.answerIntent(this, account, joinUrl, nid))
            finish()
        }
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) {
            open()
            return
        }
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = open()

                // sem como desbloquear daqui (ex.: bloqueio já saindo): abre assim mesmo
                override fun onDismissError() = open()
            }
        )
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
