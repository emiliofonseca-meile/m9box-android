/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Push do app "spreed" (design, seção 4): um registro só, o do app (NotificationWork + /m9push). O NotificationWork
 * decifra e confere a assinatura; daqui o chat segue para a apresentação do Conversas (NotificationWorker do módulo
 * :talk: agrupado por conversa e por conta, responder, marcar como lida) e os "delete" cancelam só as notificações
 * da conta do push. Chamada: enquanto talk_native_calls_enabled estiver desligada fica o toque de hoje (IncomingCall).
 */
package com.nextcloud.m9box.talk

import android.app.NotificationManager
import android.content.Context
import android.util.Log
import androidx.work.Data
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import com.nextcloud.talk.m9.forAccountOf
import com.google.gson.JsonParser
import com.nextcloud.talk.jobs.NotificationWorker
import com.nextcloud.talk.utils.NotificationUtils
import com.nextcloud.talk.utils.bundle.BundleKeys
import com.nextcloud.talk.m9.TalkAccountBridge

object ConversasPush {
    private const val TAG = "M9BoxConversasPush"
    const val APP = "spreed"

    /** Chave do extra com a conta (user@host) nas notificações do app, para cancelar só as da conta do push. */
    const val EXTRA_ACCOUNT = com.nextcloud.talk.m9.M9Host.NOTIFICATION_ACCOUNT_EXTRA

    enum class Route {
        /** Fora do Conversas: segue o caminho de hoje do NotificationWork. */
        TODAYS_PATH,

        /** delete, delete-all ou delete-multiple do servidor: cancela só as notificações da conta. */
        CANCEL,

        /** Chat/sala/lembrete/gravação (e chamada, com a chave ligada): apresentação do Conversas. */
        PRESENT
    }

    /** O que fazer com um push já decifrado. Puro: o que depende do aparelho entra como parâmetro. */
    @JvmStatic
    fun route(
        app: String?,
        type: String?,
        delete: Boolean,
        deleteAll: Boolean,
        deleteMultiple: Boolean,
        nativeEnabled: Boolean,
        nativeCalls: Boolean
    ): Route = when {
        // the server's delete pushes carry no "app" ({"nid":N,"delete":true}), so they are matched before it
        delete || deleteAll || deleteMultiple -> Route.CANCEL
        app != APP -> Route.TODAYS_PATH
        !nativeEnabled -> Route.TODAYS_PATH
        type == "call" && !nativeCalls -> Route.TODAYS_PATH
        else -> Route.PRESENT
    }

    /** Campos do push decifrado que o NotificationWork do app não lê (delete-multiple e nids). */
    data class Flags(val deleteMultiple: Boolean, val nids: List<Long>)

    @JvmStatic
    fun flags(rawJson: String): Flags = runCatching {
        val o = JsonParser.parseString(rawJson).asJsonObject
        Flags(
            deleteMultiple = o.get("delete-multiple")?.asBoolean == true,
            nids = o.getAsJsonArray("nids")?.map { it.asLong } ?: emptyList()
        )
    }.getOrDefault(Flags(false, emptyList()))

    /**
     * delete / delete-all / delete-multiple do servidor (o push de delete não traz o "app"): tira as notificações da
     * conta [accountName], as do app (incluindo o toque de chamada) e as do Conversas. Nunca um cancelAll sem filtro
     * de conta.
     */
    @JvmStatic
    fun cancel(
        context: Context,
        accountName: String,
        nid: Int,
        deleteAll: Boolean,
        flags: Flags
    ) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val ids = if (flags.deleteMultiple) flags.nids else listOf(nid.toLong())
        if (deleteAll) AccountNotifications.cancelAll(nm, accountName) else ids.forEach {
            AccountNotifications.cancel(nm, accountName, it.toInt())
        }
        // notificações do Conversas: só com o Conversas ligado e se a conta já tem usuário no banco do Talk
        if (!ConversasNative.enabled(context) || !ConversasNative.talkMounted(context)) return
        runCatching {
            val account = ConversasNative.m9Account(context, accountName) ?: return
            val user = TalkAccountBridge().userForPush(account, create = false) ?: return
            if (deleteAll) {
                NotificationUtils.cancelAllNotificationsForAccount(context, user)
            } else {
                ids.forEach { NotificationUtils.cancelNotification(context, user, it) }
            }
        }.onFailure { Log.e(TAG, "cancelling the Conversas notifications failed", it) }
    }

    /**
     * Entrega o push (JSON decifrado, o mesmo que o servidor mandou) à apresentação do Conversas. Cria o usuário do
     * Talk da conta se ainda não existe, sem trocar a conta ativa do Talk. Devolve false se não deu para entregar
     * (conta sem credencial, banco indisponível): o chamador segue o caminho de hoje.
     */
    @JvmStatic
    fun present(context: Context, accountName: String, rawJson: String): Boolean = runCatching {
        val account = ConversasNative.m9Account(context, accountName) ?: return false
        val user = TalkAccountBridge().userForPush(account, create = true) ?: return false
        val data = Data.Builder()
            .putString(BundleKeys.KEY_NOTIFICATION_CLEARTEXT_SUBJECT, rawJson)
            .putLong(BundleKeys.KEY_NOTIFICATION_USER_ID, user.id!!)
            .build()
        WorkManager.getInstance(context).enqueue(OneTimeWorkRequest.Builder(NotificationWorker::class.java).setInputData(data).forAccountOf(data).build())
        true
    }.onFailure { Log.e(TAG, "handing the push to Conversas failed", it) }.getOrDefault(false)
}

/** Cancelamento de notificações do app sempre filtrado pela conta (extra [ConversasPush.EXTRA_ACCOUNT]). */
object AccountNotifications {
    /** Sem marca de conta (extra vazio) não é de conta nenhuma: nunca é cancelada em nome de uma conta. */
    @JvmStatic
    fun belongs(extra: String?, accountName: String): Boolean = !extra.isNullOrEmpty() && extra == accountName

    @JvmStatic
    fun cancel(nm: NotificationManager, accountName: String, id: Int) {
        nm.activeNotifications.firstOrNull { it.id == id }?.let {
            if (belongs(it.notification.extras?.getString(ConversasPush.EXTRA_ACCOUNT), accountName)) nm.cancel(id)
        }
    }

    /** Só as notificações marcadas com a conta; as sem marca (de outras contas ou antigas) ficam. */
    @JvmStatic
    fun cancelAll(nm: NotificationManager, accountName: String) {
        nm.activeNotifications
            .filter { it.notification.extras?.getString(ConversasPush.EXTRA_ACCOUNT) == accountName }
            .forEach { nm.cancel(it.id) }
    }
}
