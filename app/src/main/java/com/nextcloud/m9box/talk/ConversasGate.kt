/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Portão de plano das Conversas, por conta (desenho, seção 1; mesmo padrão de Notas).
 *
 * Conversas existe para a conta quando a capability spreed está presente E a sonda
 * GET /ocs/v2.php/apps/spreed/api/v4/room não devolve 403 nem 404 (é assim que o m9plan nega o Talk no
 * plano Básico). O resultado fica guardado por conta, vale 24 h e renova em segundo plano. Sem rede (ou
 * resposta que não diz nada, como 5xx) vale o último resultado conhecido. Conta sem resultado nenhum
 * não mostra Conversas até a primeira sonda responder.
 */
package com.nextcloud.m9box.talk

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** O que a sonda concluiu. UNKNOWN = sem rede ou resposta inconclusiva: não muda o que já se sabe. */
enum class ProbeResult { AVAILABLE, UNAVAILABLE, UNKNOWN }

data class GateState(val available: Boolean, val checkedAt: Long)

/** Onde o resultado fica, sempre com a conta como chave. */
interface GateStore {
    fun get(account: String): GateState?
    fun put(account: String, state: GateState)
    fun remove(account: String)
}

class ConversasGate(
    private val store: GateStore,
    private val probe: suspend (account: String) -> ProbeResult,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val maxAgeMs: Long = DAY_MS,
    private val unavailableMaxAgeMs: Long = UNAVAILABLE_MS,
    private val pushRetryMs: Long = PUSH_RETRY_MS
) {
    private val lock = Mutex()

    /** Resposta síncrona (menu, links): só o que foi guardado. Sem resultado = não mostra. */
    fun isAvailable(account: String): Boolean = store.get(account)?.available == true

    /**
     * Sem resultado ou com resultado vencido: vale sondar de novo. "Sem Conversas" vence bem antes (15 min): a conta
     * pode ter acabado de sair do Básico e não pode ficar um dia sem Conversas nem notificações.
     */
    fun needsRefresh(account: String): Boolean =
        store.get(account)?.let { now() - it.checkedAt >= if (it.available) maxAgeMs else unavailableMaxAgeMs } ?: true

    /** Sonda agora e guarda. Devolve a disponibilidade depois da sonda. */
    suspend fun refresh(account: String): Boolean = lock.withLock {
        when (probe(account)) {
            ProbeResult.AVAILABLE -> store.put(account, GateState(true, now()))
            ProbeResult.UNAVAILABLE -> store.put(account, GateState(false, now()))
            ProbeResult.UNKNOWN -> Unit // vale o último; sem último, continua escondido
        }
        isAvailable(account)
    }

    /** Para quem pode esperar (push, abertura): resultado em dia, sondando só se faltar ou vencer. */
    suspend fun check(account: String): Boolean = if (needsRefresh(account)) refresh(account) else isAvailable(account)

    /**
     * Push do Talk chegou: o servidor só manda para quem tem Conversas, então "sem Conversas" guardado há mais de
     * [pushRetryMs] é sinal de upgrade de plano: sonda de novo antes de descartar a mensagem ou a chamada.
     * [failOpen] (chamada): conta sem resultado nenhum e sonda inconclusiva (rádio ainda acordando) vale como
     * "tem Conversas", porque o servidor só manda a chamada a quem está na sala; só resultado guardado ou sondado
     * dizendo "sem Conversas" descarta.
     */
    suspend fun checkForPush(account: String, failOpen: Boolean = false): Boolean {
        val state = store.get(account)
        val available =
            if (state != null && !state.available && now() - state.checkedAt >= pushRetryMs) refresh(account) else check(account)
        return available || (failOpen && store.get(account) == null)
    }

    /** Conta removida: o resultado dela não fica. */
    fun forget(account: String) = store.remove(account)

    companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val UNAVAILABLE_MS = 15L * 60 * 1000
        const val PUSH_RETRY_MS = 2L * 60 * 1000
    }
}
