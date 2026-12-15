/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Conversas nativo: entrada do módulo :talk (código do talk-android) dentro do app.
 *
 * O Talk não tem login nem troca de conta: o app é a fonte da verdade. Antes de abrir a lista, esta ponte
 * grava no banco do Talk a conta atual do app (servidor, usuário, senha de app) e apaga o que o app não tem
 * mais. Com a chave talk_native_enabled desligada, Conversas continua sendo a WebView (TalkActivity), que não carrega chamada.
 */
package com.nextcloud.m9box.talk

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.nextcloud.client.account.UserAccountManagerImpl
import com.nextcloud.talk.chat.ChatActivity
import com.nextcloud.talk.utils.bundle.BundleKeys
import com.nextcloud.talk.conversationlist.ConversationsListActivity
import com.nextcloud.talk.m9.M9Account
import com.nextcloud.talk.m9.M9Diag
import com.nextcloud.talk.m9.M9Host
import com.nextcloud.talk.m9.TalkAccountBridge
import com.owncloud.android.BuildConfig
import com.owncloud.android.R
import com.owncloud.android.lib.common.accounts.AccountUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object ConversasNative {
    private const val TAG = "M9BoxConversas"

    // mesmo nome que TalkDatabase.databaseName() (módulo :talk)
    private const val TALK_DATABASE = "m9_conversas.sqlite"

    /** Registra o app como hospedeiro do módulo (barato: nada do Talk é montado até alguém abrir Conversas). */
    @JvmStatic
    fun attach(app: android.app.Application) {
        M9Host.application = app
        M9Diag.enabled = BuildConfig.BUILD_TYPE == "callsTest" // persisted push diagnostics: the call test build only
        M9Host.versionName = TALK_CLIENT_VERSION
        M9Host.currentAccountName = { currentAccountName(app) }
        M9Host.nativeCalls = callsEnabled(app)
        // account removed outside AccountRemovalWork (Android settings, invalid credentials): same cleanup
        AccountManager.get(app).addOnAccountsUpdatedListener({ Thread { reconcile(app) }.start() }, null, false)
        // the process may have been dead when the account left (Android settings): reconcile once per process too
        Thread { reconcile(app) }.start()
        M9Host.accountNameOf = { login, base ->
            AccountManager.get(app).accounts.firstNotNullOfOrNull { account ->
                toM9Account(app, account)?.takeIf {
                    it.loginName == login && it.normalizedBaseUrl == base?.trim()?.trimEnd('/')
                }?.accountName
            }
        }
        M9Host.onCallPushFailed = { ctx, accountName, raw ->
            m9Account(ctx, accountName)?.let { CallFloor.show(ctx, it, raw) }
        }
        M9Host.openFromNotification = { activity, intent -> openFromNotification(activity, intent) }
    }

    /**
     * Versão do talk-android de onde vem o código do módulo. É a que o Talk manda ao servidor no User-Agent
     * ("Nextcloud-Talk v<versão>"): o servidor decide funções e supressão de push por esse User-Agent, então
     * ele segue o código do Talk (25.0.2), não a versão do app de arquivos (BuildConfig.UPSTREAM_VERSION).
     */
    private const val TALK_CLIENT_VERSION = "25.0.2"

    @JvmStatic
    fun enabled(context: Context): Boolean = context.resources.getBoolean(R.bool.talk_native_enabled)

    /**
     * Chamada nativa (CallActivity do módulo)? Chave talk_native_calls_enabled, DESLIGADA nas lojas até a prova entre
     * dois aparelhos. Desligada, nenhum botão de chamada aparece e o push de chamada só abre a conversa. Não há chamada
     * pela WebView.
     */
    @JvmStatic
    fun callsEnabled(context: Context): Boolean =
        enabled(context) && context.resources.getBoolean(R.bool.talk_native_calls_enabled)

    private enum class Result { OPENED, UNAVAILABLE, FAILED }

    /** Abre a lista de conversas da conta [accountName] (a atual do app quando nula). */
    @JvmStatic
    fun open(activity: AppCompatActivity, accountName: String?) {
        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val ctx = activity.applicationContext
                    val platformAccounts = UserAccountManagerImpl.fromContext(ctx).allUsers.map { it.toPlatformAccount() }
                    val all = platformAccounts.mapNotNull { toM9Account(ctx, it) }
                    val current = platformAccounts.firstOrNull { it.name == accountName }
                        ?.let { toM9Account(ctx, it) }
                        ?: all.firstOrNull()
                        ?: return@runCatching Result.FAILED
                    // plano sem Conversas (Básico): não abre, mesmo que o item do menu estivesse velho
                    if (!ConversasGates.check(ctx, current.accountName)) return@runCatching Result.UNAVAILABLE
                    TalkAccountBridge().ensure(current, all)
                    Result.OPENED
                }.onFailure { Log.e(TAG, "bridge failed", it) }.getOrDefault(Result.FAILED)
            }
            when (result) {
                Result.OPENED -> activity.startActivity(Intent(activity, ConversationsListActivity::class.java))
                Result.UNAVAILABLE -> Toast.makeText(activity, R.string.m9box_talk_unavailable, Toast.LENGTH_LONG).show()
                Result.FAILED -> Toast.makeText(activity, R.string.m9box_talk_open_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * Toque numa notificação do Talk (via M9EntryActivity): acha a conta pelo usuário do Talk da notificação, aplica o
     * portão de plano, torna essa conta a atual do app e do Talk (ensure) e só então abre a conversa (ou a lista).
     * Bloqueia (portão pode sondar a rede): chamar fora da thread principal.
     */
    private fun openFromNotification(activity: android.app.Activity, source: Intent) {
        val ctx = activity.applicationContext
        val result = runCatching {
            val talkUserId = source.getLongExtra(BundleKeys.KEY_INTERNAL_USER_ID, 0L)
            val bridge = TalkAccountBridge()
            val ref = if (talkUserId != 0L) bridge.userRef(talkUserId) else null
            val manager = UserAccountManagerImpl.fromContext(ctx)
            val platformAccounts = manager.allUsers.map { it.toPlatformAccount() }
            val all = platformAccounts.mapNotNull { toM9Account(ctx, it) }
            val target = pickNotificationTarget(talkUserId, ref, all, currentAccountName(ctx))
                ?: return@runCatching Result.FAILED
            if (!kotlinx.coroutines.runBlocking { ConversasGates.check(ctx, target.accountName) }) return@runCatching Result.UNAVAILABLE
            startTalk(activity, manager, bridge, target, all, source.extras)
            Result.OPENED
        }.onFailure { Log.e(TAG, "opening from a notification failed", it) }.getOrDefault(Result.FAILED)
        val message = when (result) {
            Result.UNAVAILABLE -> R.string.m9box_talk_unavailable
            Result.FAILED -> R.string.m9box_talk_open_failed
            Result.OPENED -> return
        }
        activity.runOnUiThread { Toast.makeText(activity, message, Toast.LENGTH_LONG).show() }
    }

    /**
     * Torna [target] a conta atual do app e do Talk e abre a conversa do KEY_ROOM_TOKEN de [extras] (ou a lista). Chamar
     * só depois do portão de plano.
     */
    private fun startTalk(
        activity: android.app.Activity,
        manager: UserAccountManagerImpl,
        bridge: TalkAccountBridge,
        target: M9Account,
        all: List<M9Account>,
        extras: android.os.Bundle?
    ) {
        // the Talk screens close when the app is on another account (BaseActivity): move the app first
        manager.setCurrentOwnCloudAccount(target.accountName)
        val talkUser = bridge.ensure(target, all)
        val token = extras?.getString(BundleKeys.KEY_ROOM_TOKEN)
        val next = Intent(activity, if (token != null) ChatActivity::class.java else ConversationsListActivity::class.java)
        extras?.let { next.putExtras(it) }
        next.putExtra(BundleKeys.KEY_INTERNAL_USER_ID, talkUser.id)
        // CLEAR_TOP alone recreates an existing instance. With SINGLE_TOP it would be reused through onNewIntent, which
        // keeps the room and the user of the old screen: the tap on a push of account B never opened B's chat.
        next.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP
        // the link screen lives in a task of its own (empty taskAffinity): the chat goes to the task of the app
        if (activity is M9LinkActivity) next.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity.startActivity(next)
    }

    /**
     * Link m9box://call?host=..&token=.. ([M9LinkActivity]): resolve a conta ENTRE as logadas ([M9CallLink.resolve]),
     * aplica o portão de plano e abre a conversa nativa; com chamada em andamento (e chamada nativa ligada) entra nela
     * pelo mesmo caminho do botão de entrar. Nunca WebView nem navegador. Bloqueia (rede): fora da thread principal.
     * Devolve o texto a mostrar quando NÃO abriu a conversa (a [M9LinkActivity] o mostra num diálogo), ou null.
     */
    internal fun openCallLink(activity: android.app.Activity, raw: String?): Int? {
        val ctx = activity.applicationContext
        val link = M9CallLink.parse(raw)
        val message = if (link == null) {
            R.string.m9box_call_link_invalid
        } else runCatching {
            val manager = UserAccountManagerImpl.fromContext(ctx)
            val all = manager.allUsers.map { it.toPlatformAccount() }.mapNotNull { toM9Account(ctx, it) }
            when (val pick = M9CallLink.resolveWithin(link, all) { account, ms -> probeRoom(account, link.token, ms) }) {
                M9CallLink.Pick.NoAccount -> R.string.m9box_call_link_no_account
                M9CallLink.Pick.NotFound -> R.string.m9box_call_link_not_found
                M9CallLink.Pick.Unreachable -> R.string.m9box_call_link_unreachable
                is M9CallLink.Pick.Open -> {
                    val target = pick.account
                    if (!kotlinx.coroutines.runBlocking { ConversasGates.check(ctx, target.accountName) }) {
                        R.string.m9box_talk_unavailable
                    } else {
                        val extras = android.os.Bundle().apply {
                            putString(BundleKeys.KEY_ROOM_TOKEN, link.token)
                            // join muted, camera off; ChatActivity re-checks hasCall and recording consent before it starts anything
                            if (pick.hasCall && M9Host.nativeCalls) {
                                putBoolean(BundleKeys.KEY_START_CALL_AFTER_ROOM_SWITCH, true)
                                putBoolean(BundleKeys.KEY_JOIN_MUTED_CAMERA_OFF, true)
                            } else if (pick.canStartCall && M9Host.nativeCalls) {
                                // no call yet: ChatActivity re-checks everything and only then asks to start one
                                putBoolean(BundleKeys.KEY_OFFER_START_CALL, true)
                            }
                        }
                        startTalk(activity, manager, TalkAccountBridge(), target, all, extras)
                        return null
                    }
                }
            }
        }.onFailure { Log.e(TAG, "opening a call link failed", it) }.getOrDefault(R.string.m9box_talk_open_failed)
        return message
    }

    /**
     * GET da sala no servidor da PRÓPRIA conta com as credenciais dela (nunca o host do link). Sem redirecionamento
     * (a credencial não sai do servidor da conta) e com prazo de [timeoutMs] (conexão + leitura). 200 = viu a sala;
     * 403/404 = o servidor respondeu que não; o resto (timeout, offline, 5xx, 401) = sem resposta útil.
     */
    private fun probeRoom(account: M9Account, token: String, timeoutMs: Int): M9CallLink.Probe = runCatching {
        val url = java.net.URL("${account.normalizedBaseUrl}/ocs/v2.php/apps/spreed/api/v4/room/$token?format=json")
        val c = url.openConnection() as java.net.HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = timeoutMs / 2
            c.readTimeout = timeoutMs / 2
            c.setRequestProperty("OCS-APIRequest", "true")
            c.setRequestProperty("Accept", "application/json")
            val basic = android.util.Base64.encodeToString("${account.loginName}:${account.password}".toByteArray(), android.util.Base64.NO_WRAP)
            c.setRequestProperty("Authorization", "Basic $basic")
            when (c.responseCode) {
                200 -> {
                    val data = org.json.JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getJSONObject("ocs").getJSONObject("data")
                    M9CallLink.Probe.Seen(M9CallLink.Room(data.optBoolean("hasCall", false), data.optBoolean("canStartCall", false)))
                }
                403, 404 -> M9CallLink.Probe.NotFound
                else -> M9CallLink.Probe.Unreachable
            }
        } finally {
            c.disconnect()
        }
    }.getOrDefault(M9CallLink.Probe.Unreachable)

    /**
     * A conta que a notificação nomeia. Nomeou um usuário do Talk (id != 0) e a linha sumiu ou a conta saiu do app:
     * null, não abre nada (nunca cai na conta atual: abriria a conversa de B com a sessão de A).
     * Sem usuário nomeado (notificação antiga): a conta atual.
     */
    internal fun pickNotificationTarget(
        talkUserId: Long,
        ref: com.nextcloud.talk.m9.TalkUserRef?,
        all: List<M9Account>,
        currentName: String?
    ): M9Account? =
        if (talkUserId != 0L) {
            ref?.let { r -> all.firstOrNull { it.loginName == r.loginName && it.normalizedBaseUrl == r.baseUrl?.trim()?.trimEnd('/') } }
        } else {
            currentName?.let { name -> all.firstOrNull { it.accountName == name } }
        }

    /** Tudo do Talk que pertence a conta que o app não tem mais: portão, notificações do app e dados do Talk. */
    private fun reconcile(app: android.app.Application) {
        runCatching {
            val names = AccountManager.get(app).getAccountsByType(app.getString(R.string.account_type)).map { it.name }.toSet()
            runCatching { ConversasGates.retainOnly(app, names) }
            runCatching {
                val nm = app.getSystemService(android.app.NotificationManager::class.java)
                nm.activeNotifications
                    .mapNotNull { it.notification.extras?.getString(ConversasPush.EXTRA_ACCOUNT) }
                    .filter { it.isNotEmpty() && it !in names }
                    .toSet()
                    .forEach { AccountNotifications.cancelAll(nm, it) }
            }
            pruneIfMounted(app)
        }.onFailure { Log.e(TAG, "reconciling the accounts failed", it) }
    }

    /**
     * A conta [removedAccountName] saiu do app: apaga tudo do Talk dela (usuário e senha de app, conversas, histórico,
     * notificações, caches) e o resultado do portão de plano. Só mexe no Talk se o banco dele existe, para não montar o
     * Talk em quem nunca abriu Conversas.
     */
    @JvmStatic
    fun onAccountRemoved(context: Context, removedAccountName: String?) {
        if (removedAccountName != null) {
            ConversasGates.get(context).forget(removedAccountName)
            // notificações do app dessa conta (fallback do NotificationWork, toque de chamada) não ficam na bandeja
            runCatching {
                AccountNotifications.cancelAll(context.getSystemService(android.app.NotificationManager::class.java), removedAccountName)
            }
        }
        pruneIfMounted(context)
    }

    /** O Talk já foi aberto neste aparelho (o banco dele existe)? Quem nunca abriu Conversas não monta o Talk. */
    @JvmStatic
    fun talkMounted(context: Context): Boolean = context.getDatabasePath(TALK_DATABASE).exists()

    private fun pruneIfMounted(context: Context) {
        if (!talkMounted(context)) return
        runCatching {
            val platformAccounts = UserAccountManagerImpl.fromContext(context).allUsers.map { it.toPlatformAccount() }
            TalkAccountBridge().prune(platformAccounts.mapNotNull { toM9Account(context, it) })
        }.onFailure { Log.e(TAG, "pruning the Talk data failed", it) }
    }

    /** Conta atual do app (a que Conversas deve seguir); usado pelo guarda de conta das telas do Talk. */
    @JvmStatic
    fun currentAccountName(context: Context): String? =
        runCatching { UserAccountManagerImpl.fromContext(context).user.accountName }.getOrNull()

    /** A conta do app com esse nome, no formato da ponte do Talk (null se saiu do app ou sem credencial). */
    @JvmStatic
    fun m9Account(context: Context, accountName: String): M9Account? =
        AccountManager.get(context).accounts.firstOrNull { it.name == accountName }?.let { toM9Account(context, it) }

    private fun toM9Account(context: Context, account: Account): M9Account? {
        val am = AccountManager.get(context)
        val base = am.getUserData(account, AccountUtils.Constants.KEY_OC_BASE_URL) ?: return null
        val credentials = AccountUtils.getCredentialsForAccount(context, account) ?: return null
        val userId = am.getUserData(account, AccountUtils.Constants.KEY_USER_ID) ?: credentials.username
        val display = am.getUserData(account, AccountUtils.Constants.KEY_DISPLAY_NAME)
        return M9Account(
            accountName = account.name,
            baseUrl = base,
            userId = userId,
            loginName = credentials.username,
            password = credentials.authToken,
            displayName = display
        )
    }
}
