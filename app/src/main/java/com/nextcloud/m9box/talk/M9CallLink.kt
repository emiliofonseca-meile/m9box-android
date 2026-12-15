/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.talk

import com.nextcloud.talk.m9.M9Account
import com.nextcloud.talk.m9.M9Host
import java.net.URI
import java.net.URLDecoder

/**
 * Link de reunião m9box://call?host=<host do Box>&token=<token>. Qualquer app pode registrar o esquema m9box, então o
 * link é só uma DICA: nunca se manda credencial ao host do link; a conta sai das que já estão no app e o servidor
 * consultado é sempre o da própria conta.
 */
object M9CallLink {
    data class Link(val host: String, val token: String)

    /** A conta vê a sala; [hasCall] = chamada em andamento. */
    data class Room(val hasCall: Boolean, val canStartCall: Boolean = false)

    /** Resposta de UMA consulta: viu a sala, o servidor respondeu 403/404, ou não respondeu (timeout, offline, 5xx...). */
    sealed interface Probe {
        data class Seen(val room: Room) : Probe
        object NotFound : Probe
        object Unreachable : Probe
    }

    sealed interface Pick {
        data class Open(val account: M9Account, val hasCall: Boolean, val canStartCall: Boolean = false) : Pick
        /** Os servidores responderam e nenhuma conta vê a sala, ou não há conta nenhuma. */
        object NoAccount : Pick
        /** Conta do host exato: o servidor dela respondeu que a sala não existe / é proibida. */
        object NotFound : Pick
        /** Nenhum servidor respondeu (rede) e nenhuma conta viu a sala. */
        object Unreachable : Pick
    }

    const val MAX_ACCOUNTS = 8
    const val BUDGET_MS = 10_000L
    const val PROBE_MS = 4_000

    private val HOST = Regex("^(?=.{1,253}$)[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*$")
    private val TOKEN = Regex("^[a-zA-Z0-9]{4,32}$")

    /** Domínio do link de reunião https://reuniao.m9.network/<host do Box>/call/<token> (mesmo sentido do m9box://call). */
    const val MEETING_HOST = M9Host.MEETING_HOST
    private val MEETING_PATH = Regex("^/([A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?)/call/([a-zA-Z0-9]{4,32})/?$")

    /** Link de reunião https do nosso domínio (só o formato da URL; quem valida é [parse]). */
    fun isMeetingUrl(raw: String?): Boolean =
        runCatching { URI(withoutQuery(raw ?: return false)) }.getOrNull()
            ?.let { "https".equals(it.scheme, true) && MEETING_HOST.equals(it.host, true) } == true

    // no link https a query e o fragmento são ignorados: caractere inválido neles (espaço, |) não pode recusar o link
    private fun withoutQuery(raw: String): String =
        if (raw.startsWith("https:", true)) raw.substringBefore('#').substringBefore('?') else raw

    /** Devolve o link validado ou null (esquema/host do link errados, host que não é nome DNS puro, token fora do formato). */
    fun parse(raw: String?): Link? {
        val uri = runCatching { URI(withoutQuery(raw ?: return null)) }.getOrNull() ?: return null
        if ("https".equals(uri.scheme, true)) return parseMeeting(uri)
        if (!"m9box".equals(uri.scheme, true) || !"call".equals(uri.host, true)) return null
        if (!uri.path.isNullOrEmpty() && uri.path != "/") return null
        val params = (uri.rawQuery ?: return null).split('&').mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null else it.substring(0, i) to runCatching { URLDecoder.decode(it.substring(i + 1), "UTF-8") }.getOrNull()
        }
        // repetido = ambíguo: não escolhe um dos dois
        val hosts = params.filter { it.first == "host" }
        val tokens = params.filter { it.first == "token" }
        if (hosts.size != 1 || tokens.size != 1) return null
        val host = hosts[0].second?.trim()?.lowercase() ?: return null
        val token = tokens[0].second ?: return null
        if (!HOST.matches(host) || !TOKEN.matches(token)) return null
        return Link(host, token)
    }

    // porta, usuário e outro domínio: fora. Query e fragmento são ignorados.
    private fun parseMeeting(uri: URI): Link? {
        if (!MEETING_HOST.equals(uri.host, true) || uri.port != -1 || uri.userInfo != null) return null
        val m = MEETING_PATH.matchEntire(uri.rawPath ?: return null) ?: return null
        val host = m.groupValues[1].lowercase()
        return if (HOST.matches(host)) Link(host, m.groupValues[2]) else null
    }

    /** Host (minúsculo) do servidor da conta, ou null. */
    fun hostOf(baseUrl: String): String? = runCatching { URI(baseUrl.trim()).host?.lowercase() }.getOrNull()

    /**
     * Conta do link: a do host exato; sem host exato (alias, ex. box.alias.example -> box.cliente.example), consulta o servidor
     * PRÓPRIO de cada conta logada, na ordem, e a primeira que vê a sala ganha. Limites: no máximo [MAX_ACCOUNTS] contas e
     * [BUDGET_MS] de relógio no total; [probe] recebe o prazo (ms) que ainda cabe. Ninguém viu a sala: host exato com
     * resposta 403/404 = NotFound; qualquer consulta sem resposta = Unreachable (tentar de novo resolve); senão NoAccount.
     */
    fun resolve(
        link: Link,
        accounts: List<M9Account>,
        clock: () -> Long = System::currentTimeMillis,
        probe: (M9Account, Int) -> Probe
    ): Pick {
        val exact = accounts.filter { hostOf(it.baseUrl) == link.host }
        val candidates = (exact.ifEmpty { accounts }).take(MAX_ACCOUNTS)
        val start = clock()
        var unreachable = false
        var notFound = false
        for (a in candidates) {
            val left = BUDGET_MS - (clock() - start)
            if (left < MIN_PROBE_MS) { unreachable = true; break }
            when (val r = probe(a, minOf(left, PROBE_MS.toLong()).toInt())) {
                is Probe.Seen -> return Pick.Open(a, r.room.hasCall, r.room.canStartCall)
                Probe.NotFound -> notFound = true
                Probe.Unreachable -> unreachable = true
            }
        }
        return when {
            unreachable -> Pick.Unreachable
            exact.isNotEmpty() && notFound -> Pick.NotFound
            else -> Pick.NoAccount
        }
    }

    /**
     * [resolve] com prazo DURO: HttpURLConnection não limita DNS nem conexão presa, então a resolução roda numa thread
     * daemon e quem chama espera no máximo [hardMs]; estourou = Unreachable (a thread solta morre sozinha no timeout do SO).
     */
    fun resolveWithin(
        link: Link,
        accounts: List<M9Account>,
        hardMs: Long = BUDGET_MS,
        probe: (M9Account, Int) -> Probe
    ): Pick {
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "m9-call-link").apply { isDaemon = true } }
        return try {
            pool.submit<Pick> { resolve(link, accounts, probe = probe) }.get(hardMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            Pick.Unreachable
        } catch (e: java.util.concurrent.ExecutionException) {
            Pick.Unreachable
        } finally {
            pool.shutdownNow()
        }
    }

    private const val MIN_PROBE_MS = 500
}
