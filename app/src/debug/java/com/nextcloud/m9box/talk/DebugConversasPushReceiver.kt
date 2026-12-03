/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * SÓ DEBUG (não entra no release): empurra para ConversasPush um payload de push já "decifrado", para provar a
 * apresentação e o cancelamento no aparelho sem um FCM de verdade (o push real vem assinado pelo servidor e o
 * NotificationWork o confere antes de chegar aqui). Mesmas funções do NotificationWork: route, present e cancel.
 * Uso: adb shell am broadcast -n <pacote>/com.nextcloud.m9box.talk.DebugConversasPushReceiver
 *        --es account <user@host> --es json '<payload>'
 */
package com.nextcloud.m9box.talk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.gson.JsonParser

class DebugConversasPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val account = intent.getStringExtra("account") ?: return
        val json = intent.getStringExtra("json") ?: return
        val pending = goAsync()
        Thread {
            try {
                val o = JsonParser.parseString(json).asJsonObject
                val flags = ConversasPush.flags(json)
                val delete = o.get("delete")?.asBoolean == true
                val deleteAll = o.get("delete-all")?.asBoolean == true
                val route = ConversasPush.route(
                    o.get("app")?.asString,
                    o.get("type")?.asString,
                    delete,
                    deleteAll,
                    flags.deleteMultiple,
                    ConversasNative.enabled(context),
                    ConversasNative.callsEnabled(context)
                )
                Log.i("M9DebugPush", "route=$route")
                when (route) {
                    ConversasPush.Route.CANCEL ->
                        ConversasPush.cancel(context, account, o.get("nid")?.asInt ?: 0, deleteAll, flags)
                    ConversasPush.Route.PRESENT ->
                        Log.i("M9DebugPush", "present=" + ConversasPush.present(context, account, json))
                    ConversasPush.Route.TODAYS_PATH -> Log.i("M9DebugPush", "todays path (not handled here)")
                }
            } finally {
                pending.finish()
            }
        }.start()
    }
}
