/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Proxy de push do Box: cada servidor tem o seu em <URL do Box>/m9push (mesmo protocolo do proxy
 * oficial do Nextcloud, mais o campo platform=fcm). Aqui só se monta o pedido; o envio é do chamador.
 */
package com.nextcloud.m9box.push

import com.google.gson.Gson
import com.owncloud.android.datamodel.ArbitraryDataProvider
import com.owncloud.android.datamodel.PushConfigurationState
import com.owncloud.android.utils.PushUtils
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

object PushProxy {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** URL do proxy da conta: a base do servidor sem barra final + /m9push. */
    @JvmStatic
    fun url(baseUrl: String): String = baseUrl.trimEnd('/') + "/m9push"

    fun registerRequest(
        baseUrl: String,
        pushToken: String,
        deviceIdentifier: String,
        signature: String,
        userPublicKey: String,
        userAgent: String
    ): Request = Request.Builder()
        .url(url(baseUrl) + "/devices")
        .header("User-Agent", userAgent)
        .post(
            FormBody.Builder()
                .add("pushToken", pushToken)
                .add("deviceIdentifier", deviceIdentifier)
                .add("deviceIdentifierSignature", signature)
                .add("userPublicKey", userPublicKey)
                .add("platform", "fcm")
                .build()
        )
        .build()

    fun unregisterRequest(
        baseUrl: String,
        deviceIdentifier: String,
        signature: String,
        userPublicKey: String
    ): Request = Request.Builder()
        .url(url(baseUrl) + "/devices")
        .delete(
            FormBody.Builder()
                .add("deviceIdentifier", deviceIdentifier)
                .add("deviceIdentifierSignature", signature)
                .add("userPublicKey", userPublicKey)
                .build()
        )
        .build()

    /** Bloqueante: chamar fora da thread principal. 200 e 202 contam como sucesso. */
    @JvmStatic
    fun register(
        baseUrl: String,
        pushToken: String,
        deviceIdentifier: String,
        signature: String,
        userPublicKey: String,
        userAgent: String
    ): Boolean = send(registerRequest(baseUrl, pushToken, deviceIdentifier, signature, userPublicKey, userAgent))

    /** Bloqueante. Desfazer um registro que já não existe (404) também conta como sucesso. */
    @JvmStatic
    fun unregister(baseUrl: String, deviceIdentifier: String, signature: String, userPublicKey: String): Boolean =
        send(unregisterRequest(baseUrl, deviceIdentifier, signature, userPublicKey), okWhen404 = true)

    /**
     * Conta removida do app: desfaz o registro no proxy e esquece o estado guardado (KEY_PUSH). Se o estado ficasse,
     * ao readicionar a conta o pushRegistrationToServer veria o mesmo token já "registrado" e nunca mais registraria
     * no proxy: a conta ficava sem push (o estado vale por nome de conta, não por login). Esquece mesmo se o proxy
     * não respondeu: o servidor apaga o aparelho junto com a senha de app, e um estado velho só impede o registro.
     */
    fun forgetAccount(
        provider: ArbitraryDataProvider,
        accountName: String,
        serverUrl: String,
        unregister: (String, String, String, String) -> Boolean = ::unregister
    ) {
        val stored = provider.getValue(accountName, PushUtils.KEY_PUSH)
        if (stored.isEmpty()) return
        val state = Gson().fromJson(stored, PushConfigurationState::class.java)
        unregister(serverUrl, state.deviceIdentifier, state.deviceIdentifierSignature, state.userPublicKey)
        provider.deleteKeyForAccount(accountName, PushUtils.KEY_PUSH)
    }

    private fun send(request: Request, okWhen404: Boolean = false): Boolean = try {
        http.newCall(request).execute().use { it.isSuccessful || (okWhen404 && it.code == 404) }
    } catch (e: IOException) {
        false
    }
}
