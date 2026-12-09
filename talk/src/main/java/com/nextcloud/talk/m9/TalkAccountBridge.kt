/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.content.Context
import android.util.Log
import androidx.core.content.pm.ShortcutManagerCompat
import autodagger.AutoInjector
import com.nextcloud.talk.api.NcApi
import com.nextcloud.talk.application.NextcloudTalkApplication
import com.nextcloud.talk.data.user.model.User
import com.nextcloud.talk.users.UserManager
import com.nextcloud.talk.utils.NotificationUtils
import com.nextcloud.talk.utils.preferences.AppPreferences
import com.nextcloud.talk.utils.ApiUtils
import okhttp3.Cache
import okhttp3.JavaNetCookieJar
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import java.net.CookieManager
import javax.inject.Inject

/** An account of the host app, as far as the Talk needs to know it. [password] is the app password. */
data class M9Account(
    /** Android account name (user@host): the key the app uses everywhere. */
    val accountName: String,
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

    @Inject
    lateinit var cache: Cache

    @Inject
    lateinit var accountCookies: AccountCookies

    @Inject
    lateinit var appPreferences: AppPreferences

    init {
        NextcloudTalkApplication.sharedApplication!!.componentApplication.inject(this)
    }

    /**
     * @param account the app account to open Conversas for
     * @param appAccounts every account the app has (login name to base url), to drop what the app removed
     */
    fun ensure(account: M9Account, appAccounts: List<M9Account> = listOf(account)): User {
        prune(appAccounts)

        // another account than the one the Talk had open: nothing keyed by file name may carry over
        val previous = userManager.currentUser.blockingGet()?.let { TalkUserRef(it.id!!, it.username, it.baseUrl) }
        if (M9AccountPolicy.mustWipeSharedCaches(previous, account)) wipeSharedCaches()
        M9Host.activeAccountName = account.accountName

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
        // insert or update (id == null inserts); the row id comes back through the query below
        userManager.updateOrCreateUser(user).blockingGet()
        refreshCapabilities(find(account))

        // M9: active LAST. refreshCapabilities rewrites the whole row from an object read before the user was
        // active, which resets the `current` flag; with the flag cleared the Talk falls back to the first user in
        // the table, i.e. another account (found with two accounts: the list of account 1 showed up for account 2).
        val stored = find(account)
        userManager.setUserAsActive(stored).blockingGet()
        val active = userManager.currentUser.blockingGet()
        check(active?.id == stored.id) { "the Talk did not switch to the app's account" }
        return userManager.getUserWithInternalId(stored.id!!).blockingGet()
    }

    /**
     * M9: the account's Talk user for a push (design section 4), or null when there is none and [create] is false.
     * Unlike [ensure] it never changes which account is active nor wipes caches: a push for account B must not
     * switch the Talk under an account A screen. A new row gets its capabilities fetched (the presentation needs them).
     * Blocking: call it off the main thread.
     */
    fun userForPush(account: M9Account, create: Boolean): User? {
        val existing = userManager.users.blockingGet().firstOrNull { matches(it, account) }
        if (existing == null && !create) return null
        if (existing != null && existing.token == account.password) return existing
        if (existing != null) {
            // M9: only the password. A whole-row write from this (possibly stale) read could put back `current` = true
            // on a row that [ensure] has just made inactive.
            userManager.updateCredentials(existing.id!!, account.password, account.displayName ?: existing.displayName)
            return find(account)
        }
        val user = User().apply {
            baseUrl = account.normalizedBaseUrl
            username = account.loginName
            userId = account.userId
            token = account.password
            displayName = account.displayName
            scheduledForDeletion = false
        }
        userManager.updateOrCreateUser(user).blockingGet()
        refreshCapabilities(find(account))
        return find(account)
    }

    /** The Talk user row [talkUserId] (what a notification's KEY_INTERNAL_USER_ID names), or null. Blocking. */
    fun userRef(talkUserId: Long): TalkUserRef? =
        userManager.users.blockingGet().firstOrNull { it.id == talkUserId }
            ?.let { TalkUserRef(it.id!!, it.username, it.baseUrl) }

    private fun matches(user: User, account: M9Account) =
        user.username == account.loginName && user.baseUrl?.trimEnd('/') == account.normalizedBaseUrl

    private fun find(account: M9Account): User = userManager.users.blockingGet().first {
        it.username == account.loginName && it.baseUrl?.trimEnd('/') == account.normalizedBaseUrl
    }

    /**
     * Deletes everything the Talk holds for every account the app no longer has: the user row and, through the foreign
     * keys, its conversations and chat history; its notifications; its queued messages and playback speed; and the
     * caches that are not keyed by account. Blocking. Called when the app removes an account and before each [ensure].
     */
    fun prune(appAccounts: List<M9Account>) {
        M9Shortcuts.sweep(NextcloudTalkApplication.sharedApplication!!.applicationContext)
        accountCookies.retainOnly(appAccounts.map { it.loginName to it.normalizedBaseUrl })
        val all = userManager.users.blockingGet()
        val stale = M9AccountPolicy.staleUsers(all.map { TalkUserRef(it.id!!, it.username, it.baseUrl) }, appAccounts).toSet()
        if (stale.isEmpty()) return
        val context = NextcloudTalkApplication.sharedApplication!!.applicationContext
        for (talkUser in all.filter { it.id in stale }) {
            Log.d(TAG, "dropping the Talk data of an account the app no longer has (id=${talkUser.id})")
            NotificationUtils.cancelAllNotificationsForAccount(context, talkUser)
            // queued sends, read markers and catch-ups of this account must not run after it is gone
            M9Work.cancelAll(context, talkUser.id!!)
            val shortcutPrefix = "conversation_${talkUser.id}_"
            ShortcutManagerCompat.removeLongLivedShortcuts(
                context,
                ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }.filter { it.startsWith(shortcutPrefix) }
            )
            appPreferences.deleteAllMessageQueuesFor(talkUser.id.toString())
            userManager.deleteUser(talkUser.id!!)
        }
        // the shared caches have no account in their key: out with all of them (they refill on demand)
        wipeSharedCaches()
    }

    private fun wipeSharedCaches() {
        val context = NextcloudTalkApplication.sharedApplication!!.applicationContext
        TalkCaches.wipe(context, cache)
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
                userManager.updateCapabilities(user)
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
