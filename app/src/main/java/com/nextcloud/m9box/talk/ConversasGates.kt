/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * O portão de plano de verdade (SharedPreferences por conta + sonda HTTP) e as portas de entrada dele.
 */
package com.nextcloud.m9box.talk

import android.accounts.AccountManager
import android.content.Context
import com.nextcloud.m9box.sync.M9BoxSync
import com.owncloud.android.lib.common.accounts.AccountUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Um arquivo de preferências, chaves "<conta>|available" e "<conta>|checkedAt": nada sem a conta na chave. */
class PrefsGateStore(context: Context) : GateStore {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun get(account: String): GateState? =
        if (prefs.contains("$account|checkedAt")) {
            GateState(prefs.getBoolean("$account|available", false), prefs.getLong("$account|checkedAt", 0))
        } else null

    override fun put(account: String, state: GateState) {
        prefs.edit().putBoolean("$account|available", state.available).putLong("$account|checkedAt", state.checkedAt).apply()
    }

    override fun remove(account: String) {
        prefs.edit().remove("$account|available").remove("$account|checkedAt").apply()
    }

    /** Conta que saiu do app (também por Configurações do Android) não deixa resultado velho para trás. */
    fun retainOnly(accounts: Set<String>) {
        val stale = prefs.all.keys.filter { it.endsWith("|available") || it.endsWith("|checkedAt") }
            .filter { it.substringBeforeLast('|') !in accounts }
        if (stale.isNotEmpty()) prefs.edit().apply { stale.forEach { remove(it) } }.apply()
    }

    fun seeded() = prefs.getBoolean("seeded", false)

    fun markSeeded() = prefs.edit().putBoolean("seeded", true).apply()

    companion object {
        const val FILE = "m9box_conversas_gate"
    }
}

object ConversasGates {
    /** Apaga o resultado de toda conta que não está mais na lista (ver [PrefsGateStore.retainOnly]). */
    @JvmStatic
    fun retainOnly(context: Context, accounts: Set<String>) {
        get(context) // semeia antes (instalação antiga) para não apagar o que a semente ainda vai gravar
        PrefsGateStore(context).retainOnly(accounts)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var instance: ConversasGate? = null

    @JvmStatic
    fun get(context: Context): ConversasGate = instance ?: synchronized(this) {
        instance ?: PrefsGateStore(context).let { store ->
            seedLegacyAccounts(context.applicationContext, store)
            ConversasGate(store, { probe(context.applicationContext, it) }).also { instance = it }
        }
    }

    /**
     * Antes do portão o item Conversas (WebView) aparecia para todas as contas. Na atualização de uma instalação
     * existente, as contas que o app já tem entram como "disponível" com checkedAt = 0 (vencido): continuam abrindo
     * links e notificações até a primeira sonda, que então confirma ou esconde. Instalação nova não semeia: conta nova
     * fica escondida até a sonda (desenho, seção 1). Roda uma vez (chave "seeded").
     */
    private fun seedLegacyAccounts(context: Context, store: PrefsGateStore) {
        if (store.seeded()) return
        runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (info.lastUpdateTime > info.firstInstallTime) {
                AccountManager.get(context).getAccountsByType(context.getString(com.owncloud.android.R.string.account_type))
                    .forEach { if (store.get(it.name) == null) store.put(it.name, GateState(true, 0)) }
            }
        }
        store.markSeeded()
    }

    /** Sonda com a credencial da conta (a mesma senha de app do resto do app). Sem credencial, não decide. */
    private suspend fun probe(context: Context, accountName: String): ProbeResult {
        val am = AccountManager.get(context)
        val account = am.getAccountsByType(context.getString(com.owncloud.android.R.string.account_type))
            .firstOrNull { it.name == accountName } ?: return ProbeResult.UNKNOWN
        val base = am.getUserData(account, AccountUtils.Constants.KEY_OC_BASE_URL) ?: return ProbeResult.UNKNOWN
        val auth = runCatching { AccountUtils.getCredentialsForAccount(context, account)?.toOkHttpCredentials() }.getOrNull()
            ?: return ProbeResult.UNKNOWN
        return ConversasProbe(M9BoxSync.okHttp(), base, auth).run()
    }

    /** Menu e links: resposta síncrona do que está guardado; se faltar ou vencer, renova em segundo plano. */
    @JvmStatic
    @JvmOverloads
    fun isAvailable(context: Context, accountName: String?, onChanged: Runnable? = null): Boolean {
        if (accountName == null) return false
        val gate = get(context)
        val before = gate.isAvailable(accountName)
        if (gate.needsRefresh(accountName)) {
            scope.launch {
                val after = gate.refresh(accountName)
                if (after != before) onChanged?.run()
            }
        }
        return before
    }

    /** Push e abertura: espera a sonda quando a conta ainda não tem resultado (chamar fora da thread principal). */
    suspend fun check(context: Context, accountName: String): Boolean = get(context).check(accountName)

    /** Push: como [check], mas um "sem Conversas" com mais de 2 min é re-sondado (upgrade de plano). */
    suspend fun checkForPush(context: Context, accountName: String, failOpen: Boolean = false): Boolean =
        get(context).checkForPush(accountName, failOpen)
}
