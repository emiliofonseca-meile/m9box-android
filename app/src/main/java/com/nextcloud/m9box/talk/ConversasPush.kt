/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Push do app "spreed" (design, seção 4): um registro só, o do app (NotificationWork + /m9push). O NotificationWork
 * decifra e confere a assinatura; daqui o chat segue para a apresentação do Conversas (NotificationWorker do módulo
 * :talk: agrupado por conversa e por conta, responder, marcar como lida) e os "delete" cancelam só as notificações
 * da conta do push. Chamada: com talk_native_calls_enabled ligada toca e atende na CallActivity; desligada vira um aviso
 * simples que abre a conversa. Não existe chamada pela WebView.
 */
package com.nextcloud.m9box.talk

import android.app.NotificationManager
import android.content.Context
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import androidx.work.Data
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import com.nextcloud.client.account.UserAccountManager
import com.nextcloud.client.jobs.NotificationWork
import com.nextcloud.talk.m9.CallPushText
import com.nextcloud.talk.m9.forAccountOf
import com.google.gson.JsonParser
import com.nextcloud.talk.jobs.NotificationWorker
import com.nextcloud.talk.utils.NotificationUtils
import com.nextcloud.talk.utils.bundle.BundleKeys
import com.nextcloud.talk.m9.M9Diag
import com.nextcloud.talk.m9.M9Host
import com.nextcloud.talk.m9.TalkAccountBridge

object ConversasPush {
    private const val TAG = "M9BoxConversasPush"

    /** Quanto o push espera a entrega ao worker que acompanha a chamada (o toque já está na tela). */
    private const val FOLLOW_HANDOFF_MS = 3000L
    const val APP = "spreed"

    /** Chave do extra com a conta (user@host) nas notificações do app, para cancelar só as da conta do push. */
    const val EXTRA_ACCOUNT = com.nextcloud.talk.m9.M9Host.NOTIFICATION_ACCOUNT_EXTRA

    enum class Route {
        /** Fora do Conversas: segue o caminho de hoje do NotificationWork. */
        TODAYS_PATH,

        /** delete, delete-all ou delete-multiple do servidor: cancela só as notificações da conta. */
        CANCEL,

        /** Chat/sala/lembrete/gravação/chamada: apresentação do Conversas (chamada: toque ou aviso, pela chave). */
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
        nativeEnabled: Boolean
    ): Route = when {
        // the server's delete pushes carry no "app" ({"nid":N,"delete":true}), so they are matched before it
        delete || deleteAll || deleteMultiple -> Route.CANCEL
        app != APP -> Route.TODAYS_PATH
        !nativeEnabled -> Route.TODAYS_PATH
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
    @JvmOverloads
    fun present(context: Context, accountName: String, rawJson: String, floorRang: Boolean = false): Boolean = runCatching {
        val account = ConversasNative.m9Account(context, accountName)
            ?: return false.also { M9Diag.log(context, TAG, "present: the app has no credentials for the account") }
        val user = TalkAccountBridge().userForPush(account, create = true)
            ?: return false.also { M9Diag.log(context, TAG, "present: no Talk user for the account") }
        val data = Data.Builder()
            .putString(BundleKeys.KEY_NOTIFICATION_CLEARTEXT_SUBJECT, rawJson)
            .putLong(BundleKeys.KEY_NOTIFICATION_USER_ID, user.id!!)
            .putString(M9Host.PUSH_ACCOUNT_KEY, accountName)
            .putBoolean(M9Host.FLOOR_RANG_KEY, floorRang)
            .build()
        Log.d(TAG, "handing the push to the Conversas worker for talk user ${user.id}")
        WorkManager.getInstance(context).enqueue(OneTimeWorkRequest.Builder(NotificationWorker::class.java).setInputData(data).forAccountOf(data).build())
        true
    }.onFailure { M9Diag.log(context, TAG, "handing the push to Conversas failed", it) }.getOrDefault(false)

    /**
     * Push de chamada: nunca termina na notificacao generica. Se a entrega ao Conversas falhar, o piso toca a chamada
     * nativa so com o push (e a sala, se vier a tempo). Devolve false so se nem o piso mostrou nada.
     */
    @JvmStatic
    fun presentCall(context: Context, accountName: String, rawJson: String): Boolean = presentOrFloor(
        present = { !M9Diag.forced(context, "floor") && present(context, accountName, rawJson) },
        floor = {
            runCatching {
                val account = ConversasNative.m9Account(context, accountName) ?: return@runCatching false
                CallFloor.show(context, account, rawJson)
            }.onFailure { M9Diag.log(context, TAG, "call push: the floor failed too", it) }.getOrDefault(false)
        },
        log = { M9Diag.log(context, TAG, it) }
    )

    /**
     * Chamada tocada no próprio recebimento do push (FirebaseMessagingService), enquanto o push ainda segura o processo
     * acordado. Trabalho em fila (WorkManager) pode rodar tarde ou nunca quando o gerenciador de bateria do aparelho
     * congela o app, e a chamada passava sem tocar. Toca o piso na hora; o worker do Conversas vem depois só para
     * acompanhar a chamada (para de tocar quando ela acaba, chamada perdida), sem tocar de novo.
     * Devolve false para qualquer outro push e para um toque que não saiu: o chamador segue o caminho em fila de hoje.
     */
    @JvmStatic
    fun ringFromPush(
        context: Context,
        accountManager: UserAccountManager,
        subject: String,
        signature: String
    ): Boolean = runCatching {
        val push = NotificationWork.decrypt(context, accountManager, subject, signature) ?: return false
        val ringing = shouldRingNow(
            push.message.app,
            push.raw,
            ConversasNative.callsEnabled(context),
            ConversasGates.get(context).isAvailable(push.accountName)
        )
        if (!ringing) return false
        val call = CallFloor.parse(push.raw) ?: return false
        // the same call delivered again (FCM may redeliver a message): one ring, one follower
        if (CallFloor.isRinging(context, call.nid, call.token)) return true
        val account = ConversasNative.m9Account(context, push.accountName) ?: return false
        if (!CallFloor.show(context, account, push.raw, CallFloor.PUSH_ROOM_TIMEOUT_MS)) return false
        follow(context, push.accountName, push.raw)
        true
    }.onFailure { M9Diag.log(context, TAG, "call push: ringing from the push failed", it) }.getOrDefault(false)

    /**
     * Entrega a chamada já tocada ao worker que a acompanha. A entrega pode criar o usuário do Talk da conta (banco,
     * capabilities pela rede): o push espera no máximo [FOLLOW_HANDOFF_MS] e a entrega termina sozinha depois.
     * Sem acompanhamento o toque ainda some no prazo do piso (90 s).
     */
    private fun follow(context: Context, accountName: String, rawJson: String) {
        val handoff = Executors.newSingleThreadExecutor()
        try {
            val handed = handoff.submit<Boolean> { present(context, accountName, rawJson, floorRang = true) }
            if (!handed.get(FOLLOW_HANDOFF_MS, TimeUnit.MILLISECONDS)) {
                M9Diag.log(context, TAG, "call push: rang from the push, but nothing follows the call")
            }
        } catch (e: TimeoutException) {
            M9Diag.log(context, TAG, "call push: the follower is still being handed over", e)
        } finally {
            handoff.shutdown() // never shutdownNow: a slow hand-over still finishes
        }
    }

    /**
     * Toca já no recebimento? Só chamada tocando (não um delete) do Conversas, com chamada nativa ligada e a conta com
     * Conversas guardado como disponível. Conta sem resultado guardado segue o caminho em fila (que sonda).
     */
    internal fun shouldRingNow(app: String?, raw: String, callsEnabled: Boolean, conversasAvailable: Boolean): Boolean =
        app == APP && CallPushText.isRinging(raw) && callsEnabled && conversasAvailable

    /** A decisao pura: o piso so entra quando a entrega ao Conversas falhou (ou lancou). */
    internal fun presentOrFloor(present: () -> Boolean, floor: () -> Boolean, log: (String) -> Unit): Boolean {
        if (runCatching(present).getOrDefault(false)) return true
        log("call push: Conversas presentation failed, using the floor")
        return floor()
    }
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
