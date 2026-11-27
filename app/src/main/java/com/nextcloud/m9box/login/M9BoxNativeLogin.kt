/*
 * M9 Box - e-mail and password login
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.login

import android.accounts.Account
import android.accounts.AccountManager
import android.content.res.ColorStateList
import android.net.Uri
import android.view.View
import android.view.autofill.AutofillManager
import android.view.inputmethod.EditorInfo
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.nextcloud.android.common.ui.theme.utils.ColorRole
import com.nextcloud.android.lib.resources.users.GenerateAppPasswordRemoteOperation
import com.owncloud.android.MainApp
import com.owncloud.android.R
import com.owncloud.android.authentication.AuthenticatorActivity
import com.owncloud.android.authentication.LoginUrlInfo
import com.owncloud.android.databinding.M9boxLoginBinding
import com.owncloud.android.lib.common.OwnCloudClientFactory
import com.owncloud.android.lib.common.OwnCloudCredentialsFactory
import com.owncloud.android.lib.common.accounts.AccountUtils
import com.owncloud.android.lib.common.utils.Log_OC
import com.owncloud.android.lib.resources.status.GetStatusRemoteOperation
import com.owncloud.android.utils.theme.ViewThemeUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * Login screen with only e-mail and password, in place of the server URL field.
 *
 * The server comes from the e-mail ([M9BoxLoginRules.serverUrl]). The password is traded for an
 * app password (ocs/v2.php/core/getapppassword) and handed to [AuthenticatorActivity.login], the
 * same path the Login Flow v2 grant takes, so account creation stays upstream code. The e-mail
 * password itself is never stored. "Log in with the browser" keeps the Login Flow v2 for what the
 * password cannot do (two-factor accounts).
 *
 * @param reloginAccount account whose credentials expired: e-mail and server are fixed and only
 *     the password is asked
 */
class M9BoxNativeLogin(
    private val activity: AuthenticatorActivity,
    private val binding: M9boxLoginBinding,
    viewThemeUtils: ViewThemeUtils,
    private val reloginAccount: Account?
) {
    private companion object {
        const val TAG = "M9BoxNativeLogin"
        const val PROBE_TIMEOUT_MS = 20_000
    }

    private sealed interface Outcome {
        data class Granted(val appPassword: String) : Outcome
        data class AlreadyAdded(val accountName: String) : Outcome
        data class Failed(val error: M9BoxLoginError) : Outcome
    }

    private val reloginServer: String? = reloginAccount?.let {
        AccountManager.get(activity).getUserData(it, AccountUtils.Constants.KEY_OC_BASE_URL)
    }

    init {
        viewThemeUtils.material.colorTextInputLayout(binding.emailContainer, ColorRole.ON_PRIMARY)
        viewThemeUtils.material.colorTextInputLayout(binding.passwordContainer, ColorRole.ON_PRIMARY)
        viewThemeUtils.platform.colorEditTextOnPrimary(binding.emailInput)
        viewThemeUtils.platform.colorEditTextOnPrimary(binding.passwordInput)
        // the library paints an unfocused field (outline, hint, eye icon) in the scheme's outline
        // gray, about 1.5:1 on the brand blue; the screen is white on blue, so are the fields
        val white = ContextCompat.getColor(activity, R.color.login_text_color)
        val onBlue = ColorStateList.valueOf(white)
        // stateful on purpose: a single-color list only sets the focused stroke
        val stroke = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(white, white))
        listOf(binding.emailContainer, binding.passwordContainer).forEach {
            it.setBoxStrokeColorStateList(stroke)
            it.defaultHintTextColor = onBlue
            it.hintTextColor = onBlue
            it.setEndIconTintList(onBlue)
        }

        // edge-to-edge: the window does not shrink for the keyboard, so pad the scroll view by hand
        // and the button stays reachable above the keyboard
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.updatePadding(top = bars.top, bottom = bars.bottom)
            insets
        }

        if (reloginAccount != null && !reloginServer.isNullOrEmpty()) {
            binding.emailInput.setText(AccountUtils.getUsernameForAccount(reloginAccount))
            binding.emailInput.isEnabled = false
            binding.loginSubtitle.setText(R.string.m9box_login_relogin)
            binding.passwordInput.requestFocus()
        }

        binding.passwordInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                onLogin()
                true
            } else {
                false
            }
        }
        binding.loginButton.setOnClickListener { onLogin() }
        binding.browserButton.setOnClickListener { onBrowser() }
    }

    /** True while this screen is the one on display (the browser fallback swaps the layout). */
    fun isShowing(): Boolean = binding.root.isAttachedToWindow

    /** The activity could not finish the login after the app password was granted. */
    fun onLoginFailed(message: String?) {
        setBusy(false)
        showError(if (message.isNullOrBlank()) activity.getString(R.string.m9box_login_error_generic) else message)
    }

    private fun email(): String = M9BoxLoginRules.normalizeEmail(binding.emailInput.text?.toString().orEmpty())

    private fun serverFor(email: String): String? =
        reloginServer?.takeIf { it.isNotEmpty() } ?: M9BoxLoginRules.domainOf(email)?.let(M9BoxLoginRules::serverUrl)

    private fun onLogin() {
        val email = email()
        val password = binding.passwordInput.text?.toString().orEmpty()
        val server = serverFor(email) ?: return showError(M9BoxLoginError.INVALID_EMAIL, null)
        if (password.isEmpty()) {
            return showError(M9BoxLoginError.EMPTY_PASSWORD, null)
        }

        setBusy(true)
        activity.lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                // the library throws on some failures; a login error must never close the app
                runCatching { requestAppPassword(server, email, password) }.getOrElse {
                    Log_OC.e(TAG, "e-mail login failed", it)
                    Outcome.Failed(M9BoxLoginError.PASSWORD_REFUSED)
                }
            }
            when (outcome) {
                is Outcome.Granted -> {
                    binding.passwordInput.text = null
                    // busy until the activity finishes or calls onLoginFailed()
                    activity.login(LoginUrlInfo(server, email, outcome.appPassword))
                }
                is Outcome.AlreadyAdded -> {
                    // the password was never checked: no "save password?" for it
                    activity.getSystemService(AutofillManager::class.java)?.cancel()
                    binding.passwordInput.text = null
                    activity.openM9BoxExistingAccount(outcome.accountName)
                }
                is Outcome.Failed -> {
                    setBusy(false)
                    showError(outcome.error, Uri.parse(server).host)
                }
            }
        }
    }

    private fun onBrowser() {
        val server = serverFor(email()) ?: return showError(M9BoxLoginError.INVALID_EMAIL, null)
        setBusy(true)
        activity.lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                runCatching { serverError(Uri.parse(server)) }.getOrElse {
                    Log_OC.e(TAG, "server check failed", it)
                    M9BoxLoginError.NO_BOX
                }
            }
            if (error == null) {
                // the form is left without a login: no "save password?" for what was typed
                activity.getSystemService(AutofillManager::class.java)?.cancel()
                // busy until the web flow layout replaces this screen
                activity.startM9BoxWebLogin(server)
            } else {
                setBusy(false)
                showError(error, Uri.parse(server).host)
            }
        }
    }

    private fun requestAppPassword(server: String, email: String, password: String): Outcome {
        val uri = Uri.parse(server)

        if (reloginAccount == null) {
            existingAccount(uri, email)?.let { return Outcome.AlreadyAdded(it) }
        }

        serverError(uri)?.let { return Outcome.Failed(it) }

        // no redirects: the Basic credentials must not follow the request to another place
        val client = OwnCloudClientFactory.createOwnCloudClient(uri, activity, false)
        client.credentials = OwnCloudCredentialsFactory.newBasicCredentials(email, password)
        val result = GenerateAppPasswordRemoteOperation().execute(client)
        // resultData throws on a failed result, so read it only after isSuccess
        val appPassword = if (result.isSuccess) result.resultData else null
        return if (!appPassword.isNullOrEmpty()) {
            Outcome.Granted(appPassword)
        } else {
            Outcome.Failed(M9BoxLoginRules.appPasswordError(result.httpCode, result.code))
        }
    }

    /** status.php over verified HTTPS, before any password leaves the device. */
    private fun serverError(uri: Uri): M9BoxLoginError? {
        val status = GetStatusRemoteOperation(activity)
            .execute(OwnCloudClientFactory.createOwnCloudClient(uri, activity, true))
        val error = M9BoxLoginRules.serverCheckError(status.code)
            ?: if (status.isSuccess) null else M9BoxLoginError.NO_BOX
        return error ?: if (platformTrusts(uri)) null else M9BoxLoginError.NO_BOX
    }

    /**
     * The app client also accepts certificates the user approved earlier in the untrusted
     * certificate dialog; the e-mail password needs one the platform itself trusts.
     */
    private fun platformTrusts(uri: Uri): Boolean = runCatching {
        val connection = URL("$uri/status.php").openConnection() as HttpsURLConnection
        connection.connectTimeout = PROBE_TIMEOUT_MS
        connection.readTimeout = PROBE_TIMEOUT_MS
        connection.instanceFollowRedirects = false
        try {
            connection.responseCode > 0
        } finally {
            connection.disconnect()
        }
    }.getOrDefault(false)

    /** Name of the account already in the app for this e-mail, if any. */
    private fun existingAccount(uri: Uri, email: String): String? {
        val name = AccountUtils.buildAccountName(uri, email)
        return AccountManager.get(activity)
            .getAccountsByType(MainApp.getAccountType(activity))
            .firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?.name
    }

    private fun setBusy(busy: Boolean) {
        binding.loginProgress.visibility = if (busy) View.VISIBLE else View.INVISIBLE
        binding.loginButton.isEnabled = !busy
        binding.browserButton.isEnabled = !busy
        binding.emailInput.isEnabled = !busy && reloginServer.isNullOrEmpty()
        binding.passwordInput.isEnabled = !busy
        if (busy) {
            binding.loginError.visibility = View.GONE
        }
    }

    private fun showError(error: M9BoxLoginError, domain: String?) {
        val message = when (error) {
            M9BoxLoginError.INVALID_EMAIL -> activity.getString(R.string.m9box_login_error_email)
            M9BoxLoginError.EMPTY_PASSWORD -> activity.getString(R.string.m9box_login_error_password_empty)
            M9BoxLoginError.NO_BOX -> activity.getString(
                R.string.m9box_login_error_no_box,
                activity.getString(R.string.app_name),
                domain?.removePrefix("box.").orEmpty()
            )
            M9BoxLoginError.MAINTENANCE -> activity.getString(R.string.maintenance_mode)
            M9BoxLoginError.WRONG_PASSWORD -> activity.getString(R.string.m9box_login_error_wrong_password)
            M9BoxLoginError.TOO_MANY_ATTEMPTS -> activity.getString(R.string.m9box_login_error_too_many)
            M9BoxLoginError.NO_NETWORK -> activity.getString(R.string.m9box_login_error_no_network)
            M9BoxLoginError.PASSWORD_REFUSED -> activity.getString(R.string.m9box_login_error_refused)
        }
        showError(message)
    }

    private fun showError(message: String) {
        binding.loginError.text = message
        binding.loginError.visibility = View.VISIBLE
    }
}
