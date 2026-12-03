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

    /** Registra o app como hospedeiro do módulo (barato: nada do Talk é montado até alguém abrir Conversas). */
    @JvmStatic
    fun attach(app: android.app.Application, versionName: String) {
        M9Host.application = app
        M9Host.versionName = versionName
    }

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
