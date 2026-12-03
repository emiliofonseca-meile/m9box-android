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
    }

    /**
     * Versão do talk-android de onde vem o código do módulo. É a que o Talk manda ao servidor no User-Agent
     * ("Nextcloud-Talk v<versão>"): o servidor decide funções e supressão de push por esse User-Agent, então
     * ele segue o código do Talk (25.0.2), não a versão do app de arquivos (BuildConfig.UPSTREAM_VERSION).
     */
    private const val TALK_CLIENT_VERSION = "25.0.2"

    @JvmStatic
    fun enabled(context: Context): Boolean = context.resources.getBoolean(R.bool.talk_native_enabled)

    /** Abre a lista de conversas da conta [accountName] (a atual do app quando nula). */
    @JvmStatic
    fun open(activity: AppCompatActivity, accountName: String?) {
        activity.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val ctx = activity.applicationContext
                    val platformAccounts = UserAccountManagerImpl.fromContext(ctx).allUsers.map { it.toPlatformAccount() }
                    val all = platformAccounts.mapNotNull { toM9Account(ctx, it) }
                    val current = platformAccounts.firstOrNull { it.name == accountName }
                        ?.let { toM9Account(ctx, it) }
                        ?: all.firstOrNull()
                        ?: return@runCatching false
                    TalkAccountBridge().ensure(current, all)
                    true
                }.onFailure { Log.e(TAG, "bridge failed", it) }.getOrDefault(false)
            }
            if (ok) {
                activity.startActivity(Intent(activity, ConversationsListActivity::class.java))
            } else {
                Toast.makeText(activity, R.string.m9box_talk_open_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * A conta saiu do app: apaga os dados do Talk dela (usuário e senha de app, conversas, histórico). Só faz
     * algo se o banco do Talk existe, para não montar o Talk em quem nunca abriu Conversas.
     */
    @JvmStatic
    fun onAccountRemoved(context: Context) {
        if (!context.getDatabasePath(TALK_DATABASE).exists()) return
        runCatching {
            val platformAccounts = UserAccountManagerImpl.fromContext(context).allUsers.map { it.toPlatformAccount() }
            TalkAccountBridge().prune(platformAccounts.mapNotNull { toM9Account(context, it) })
        }.onFailure { Log.e(TAG, "pruning the Talk data failed", it) }
    }

    private fun toM9Account(context: Context, account: Account): M9Account? {
        val am = AccountManager.get(context)
        val base = am.getUserData(account, AccountUtils.Constants.KEY_OC_BASE_URL) ?: return null
        val credentials = AccountUtils.getCredentialsForAccount(context, account) ?: return null
        val userId = am.getUserData(account, AccountUtils.Constants.KEY_USER_ID) ?: credentials.username
        val display = am.getUserData(account, AccountUtils.Constants.KEY_DISPLAY_NAME)
        return M9Account(
            baseUrl = base,
            userId = userId,
            loginName = credentials.username,
            password = credentials.authToken,
            displayName = display
        )
    }
}
