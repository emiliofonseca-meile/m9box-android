/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Quando um push do Talk é uma chamada recebida (e deve tocar), e para onde "Atender" leva.
 */
package com.nextcloud.m9box.push

object CallPush {
    /** Quanto a chamada toca antes de sumir sozinha. */
    const val TIMEOUT_MS = 45_000L

    private const val APP = "spreed"
    private const val TYPE = "call"
    private const val DIRECT_CALL = "#direct-call"
    private val TOKEN = Regex("[A-Za-z0-9]+")

    /**
     * Push de chamada do Talk: app spreed, tipo call, id = token da conversa. O Talk só põe os botões
     * de ação (cujo link termina em #direct-call) na chamada em andamento; a "chamada perdida" usa o
     * mesmo tipo mas vem sem eles, e essa não toca.
     */
    @JvmStatic
    fun isRinging(app: String?, type: String?, actionLinks: Collection<String?>): Boolean =
        app == APP && type == TYPE && actionLinks.any { it?.endsWith(DIRECT_CALL) == true }

    /** Link que abre a conversa e já entra na chamada; null se o token não for válido. */
    @JvmStatic
    fun joinUrl(baseUrl: String, token: String?): String? =
        if (token != null && TOKEN.matches(token)) baseUrl.trimEnd('/') + "/index.php/call/" + token + DIRECT_CALL
        else null
}
