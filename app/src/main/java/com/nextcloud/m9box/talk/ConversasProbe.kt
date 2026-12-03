/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * A sonda do portão de plano: capability spreed + GET .../spreed/api/v4/room (ver ConversasGate).
 */
package com.nextcloud.m9box.talk

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

class ConversasProbe(
    private val http: OkHttpClient,
    private val baseUrl: String,
    private val authHeader: String
) {
    suspend fun run(): ProbeResult = withContext(Dispatchers.IO) {
        try {
            val caps = get("/ocs/v2.php/cloud/capabilities?format=json")
            capabilityVerdict(caps.first, caps.second)
                ?: roomVerdict(get("/ocs/v2.php/apps/spreed/api/v4/room?format=json").first)
        } catch (e: IOException) {
            ProbeResult.UNKNOWN
        }
    }

    private fun get(path: String): Pair<Int, String> {
        val req = Request.Builder().url(baseUrl.trimEnd('/') + path)
            .header("Authorization", authHeader).header("OCS-APIRequest", "true").header("Accept", "application/json")
            .get().build()
        return http.newCall(req).execute().use { it.code to it.body?.string().orEmpty() }
    }

    companion object {
        /**
         * Capabilities sem spreed = o Box não tem o Talk. Null quando a resposta não decide (segue para a sala).
         * Resposta 200 que não é JSON de OCS (proxy, página de erro) não decide.
         */
        fun capabilityVerdict(code: Int, body: String): ProbeResult? {
            if (code !in 200..299) return null
            val caps = runCatching { JSONObject(body).getJSONObject("ocs").getJSONObject("data").getJSONObject("capabilities") }
                .getOrNull() ?: return null
            return if (caps.has("spreed")) null else ProbeResult.UNAVAILABLE
        }

        /** 403/404 = o plano ou o servidor não tem Conversas; 2xx = tem; o resto não diz nada. */
        fun roomVerdict(code: Int): ProbeResult = when (code) {
            403, 404 -> ProbeResult.UNAVAILABLE
            in 200..299 -> ProbeResult.AVAILABLE
            else -> ProbeResult.UNKNOWN
        }
    }
}
