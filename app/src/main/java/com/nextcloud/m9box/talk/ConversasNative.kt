/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Conversas nativo: entrada do módulo :talk (código do talk-android) dentro do app.
 *
 * O Talk não tem login nem troca de conta: o app é a fonte da verdade. Antes de abrir a lista, esta ponte
 * grava no banco do Talk a conta atual do app (servidor, usuário, senha de app) e apaga o que o app não tem
 * mais. Com a chave talk_native_enabled desligada, Conversas continua sendo a WebView (TalkActivity).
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
import com.nextcloud.talk.conversationlist.ConversationsListActivity
import com.nextcloud.talk.m9.M9Account
import com.nextcloud.talk.m9.M9Host
import com.nextcloud.talk.m9.TalkAccountBridge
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
        M9Host.versionName = TALK_CLIENT_VERSION
        M9Host.currentAccountName = { currentAccountName(app) }
        M9Host.nativeCalls = callsEnabled(app)
        M9Host.openCallInWebView = { activity, accountName, token ->
            val account = accountName ?: currentAccountName(activity)
            val base = account?.let { name ->
                AccountManager.get(activity).accounts.firstOrNull { it.name == name }
                    ?.let { AccountManager.get(activity).getUserData(it, AccountUtils.Constants.KEY_OC_BASE_URL) }
            }
            if (base != null) {
                activity.startActivity(TalkActivity.intent(activity, account, base.trimEnd('/') + "/index.php/call/" + token))
            } else {
                Toast.makeText(activity, R.string.m9box_talk_open_failed, Toast.LENGTH_LONG).show()
            }
        }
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
     * Chamada nativa (CallActivity do módulo)? Chave talk_native_calls_enabled, DESLIGADA até a prova entre dois
     * aparelhos. Desligada, ligar e atender usam a chamada da WebView e o toque do app (IncomingCall).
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
     * A conta [removedAccountName] saiu do app: apaga tudo do Talk dela (usuário e senha de app, conversas, histórico,
     * notificações, caches) e o resultado do portão de plano. Só mexe no Talk se o banco dele existe, para não montar o
     * Talk em quem nunca abriu Conversas.
     */
    @JvmStatic
    fun onAccountRemoved(context: Context, removedAccountName: String?) {
        if (removedAccountName != null) ConversasGates.get(context).forget(removedAccountName)
        if (!context.getDatabasePath(TALK_DATABASE).exists()) return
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
