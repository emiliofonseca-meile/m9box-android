/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * SÓ DEBUG (não entra no release): empurra para ConversasPush um payload de push já "decifrado", para provar a
 * apresentação e o cancelamento no aparelho sem um FCM de verdade (o push real vem assinado pelo servidor e o
 * NotificationWork o confere antes de chegar aqui). Mesmas funções do NotificationWork: route, present e cancel.
 * Uso: adb shell am broadcast -n <pacote>/com.nextcloud.m9box.talk.DebugConversasPushReceiver
 *        --es account <user@host> --es json '<payload>'
 *      ou, com talk_native_calls_enabled ligada, --es call <token> [--ez voice false] [--ez notif true] para abrir a CallActivity
 */
package com.nextcloud.m9box.talk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.gson.JsonParser
import com.nextcloud.talk.activities.CallActivity
import com.nextcloud.talk.m9.TalkAccountBridge
import com.nextcloud.talk.utils.bundle.BundleKeys

class DebugConversasPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val account = intent.getStringExtra("account") ?: return
        val pending = goAsync()
        // --es call <token>: abre a CallActivity do módulo como o ChatActivity faria (prova da chamada nativa ligada)
        intent.getStringExtra("call")?.let { token ->
            Thread {
                try {
                    val m9 = ConversasNative.m9Account(context, account) ?: return@Thread
                    val talkUser = TalkAccountBridge().ensure(m9)
                    val callIntent = Intent(context, CallActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(BundleKeys.KEY_ROOM_TOKEN, token)
                        .putExtra(BundleKeys.KEY_MODIFIED_BASE_URL, m9.normalizedBaseUrl)
                        .putExtra(BundleKeys.KEY_CONVERSATION_NAME, "Teste Conversas nativo")
                        .putExtra(BundleKeys.KEY_ROOM_ONE_TO_ONE, false)
                        .putExtra(BundleKeys.KEY_CALL_VOICE_ONLY, intent.getBooleanExtra("voice", true))
                    // --ez notif true: as "Atender" of the call notification does (internal user id of the account, flag)
                    if (intent.getBooleanExtra("notif", false)) {
                        callIntent.putExtra(BundleKeys.KEY_INTERNAL_USER_ID, talkUser.id)
                            .putExtra(BundleKeys.KEY_FROM_NOTIFICATION_START_CALL, true)
                            .putExtra(BundleKeys.KEY_PARTICIPANT_PERMISSION_CAN_PUBLISH_AUDIO, true)
                            .putExtra(BundleKeys.KEY_PARTICIPANT_PERMISSION_CAN_PUBLISH_VIDEO, true)
                    }
                    context.startActivity(callIntent)
                } finally {
                    pending.finish()
                }
            }.start()
            return
        }
        val json = intent.getStringExtra("json") ?: return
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
                    ConversasNative.enabled(context)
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
