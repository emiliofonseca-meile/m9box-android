/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.talk

import com.nextcloud.talk.m9.M9Account
import java.net.URI
import java.net.URLDecoder

/**
 * Link de reunião m9box://call?host=<host do Box>&token=<token>. Qualquer app pode registrar o esquema m9box, então o
 * link é só uma DICA: nunca se manda credencial ao host do link; a conta sai das que já estão no app e o servidor
 * consultado é sempre o da própria conta.
 */
object M9CallLink {
    data class Link(val host: String, val token: String)

    /** O que o servidor da conta diz da sala; null = a conta não vê a sala (ou o servidor não respondeu). */
    data class Room(val hasCall: Boolean)

    sealed interface Pick {
        data class Open(val account: M9Account, val hasCall: Boolean) : Pick
        object NoAccount : Pick
    }

    private val HOST = Regex("^(?=.{1,253}$)[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*$")
    private val TOKEN = Regex("^[a-zA-Z0-9]{4,32}$")

    /** Devolve o link validado ou null (esquema/host do link errados, host que não é nome DNS puro, token fora do formato). */
    fun parse(raw: String?): Link? {
        val uri = runCatching { URI(raw ?: return null) }.getOrNull() ?: return null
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

    /** Host (minúsculo) do servidor da conta, ou null. */
    fun hostOf(baseUrl: String): String? = runCatching { URI(baseUrl.trim()).host?.lowercase() }.getOrNull()

    /**
     * Conta do link: a do host exato (a primeira que vê a sala; sem nenhuma que a veja, a primeira do host, que abre só
     * o chat). Sem host exato (alias, ex. box.meile.com.br -> box.mav.com.br): consulta o servidor PRÓPRIO de cada conta
     * logada, na ordem, e a primeira que vê a sala ganha; nenhuma = NoAccount. Limite: no máximo uma consulta por conta.
     */
    fun resolve(link: Link, accounts: List<M9Account>, probe: (M9Account) -> Room?): Pick {
        val exact = accounts.filter { hostOf(it.baseUrl) == link.host }
        if (exact.isNotEmpty()) {
            exact.forEach { a -> probe(a)?.let { return Pick.Open(a, it.hasCall) } }
            return Pick.Open(exact.first(), false)
        }
        accounts.forEach { a -> probe(a)?.let { return Pick.Open(a, it.hasCall) } }
        return Pick.NoAccount
    }
}
