/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.util.Log
import autodagger.AutoInjector
import com.nextcloud.talk.api.NcApi
import com.nextcloud.talk.application.NextcloudTalkApplication
import com.nextcloud.talk.data.user.model.User
import com.nextcloud.talk.users.UserManager
import com.nextcloud.talk.utils.ApiUtils
import okhttp3.JavaNetCookieJar
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import java.net.CookieManager
import javax.inject.Inject

/** An account of the host app, as far as the Talk needs to know it. [password] is the app password. */
data class M9Account(
    val baseUrl: String,
    val userId: String,
    val loginName: String,
    val password: String,
    val displayName: String?
) {
    val normalizedBaseUrl: String get() = baseUrl.trim().trimEnd('/')
}

/**
 * M9: the one-way bridge from the app's account to the Talk's user table (design section 3).
 *
 * The host app is the source of truth: there is no Talk login. [ensure] makes the Talk's `users` row
 * for the app account exist, carry the current password and capabilities, and be the active one;
 * every Talk user the app no longer has is deleted, and with it (foreign keys) its conversations and
 * chat history. Blocking: call it off the main thread.
 */
@AutoInjector(NextcloudTalkApplication::class)
class TalkAccountBridge {

    @Inject
    lateinit var userManager: UserManager

    @Inject
    lateinit var retrofit: Retrofit

    @Inject
    lateinit var okHttpClient: OkHttpClient

    init {
        NextcloudTalkApplication.sharedApplication!!.componentApplication.inject(this)
    }

    /**
     * @param account the app account to open Conversas for
     * @param appAccounts every account the app has (login name to base url), to drop what the app removed
     */
    fun ensure(account: M9Account, appAccounts: List<M9Account> = listOf(account)): User {
        prune(appAccounts)

        val existing = userManager.users.blockingGet().firstOrNull {
            it.username == account.loginName && it.baseUrl?.trimEnd('/') == account.normalizedBaseUrl
        }
        val user = (existing ?: User()).apply {
            baseUrl = account.normalizedBaseUrl
            username = account.loginName
            userId = account.userId
            token = account.password
            displayName = account.displayName ?: displayName
            scheduledForDeletion = false
        }
        // insert or update (id == null inserts); the row id comes back through the active-user query
        userManager.updateOrCreateUser(user).blockingGet()
        val stored = userManager.users.blockingGet().first {
            it.username == account.loginName && it.baseUrl?.trimEnd('/') == account.normalizedBaseUrl
        }
        userManager.setUserAsActive(stored).blockingGet()

        refreshCapabilities(stored)
        return userManager.getUserWithInternalId(stored.id!!).blockingGet()
    }

    /**
     * Deletes every Talk user (and, through the foreign keys, its conversations and chat history) whose account
     * the app no longer has. Blocking. Called when the app removes an account and before each [ensure].
     */
    fun prune(appAccounts: List<M9Account>) {
        val keep = appAccounts.map { it.loginName to it.normalizedBaseUrl }.toSet()
        for (talkUser in userManager.users.blockingGet()) {
            if ((talkUser.username to talkUser.baseUrl?.trimEnd('/')) !in keep) {
                Log.d(TAG, "dropping the Talk data of an account the app no longer has (id=${talkUser.id})")
                userManager.deleteUser(talkUser.id!!)
            }
        }
    }

    /** Same call the CapabilitiesWorker makes, but now: the list needs the capabilities to draw. */
    private fun refreshCapabilities(user: User) {
        val ncApi = retrofit
            .newBuilder()
            .client(okHttpClient.newBuilder().cookieJar(JavaNetCookieJar(CookieManager())).build())
            .build()
            .create(NcApi::class.java)
        try {
            val overall = ncApi.getCapabilities(
                ApiUtils.getCredentials(user.username, user.token),
                ApiUtils.getUrlForCapabilities(user.baseUrl!!)
            ).retry(RETRIES).blockingFirst()
            val data = overall.ocs?.data
            if (data?.capabilities != null) {
                user.capabilities = data.capabilities
                user.serverVersion = data.serverVersion
                userManager.updateOrCreateUser(user).blockingGet()
            }
        } catch (e: Exception) {
            // offline or server down: keep the last capabilities the row has (may be none on a new account)
            Log.w(TAG, "capabilities not refreshed", e)
        }
    }

    companion object {
        private const val TAG = "TalkAccountBridge"
        private const val RETRIES = 2L
    }
}
