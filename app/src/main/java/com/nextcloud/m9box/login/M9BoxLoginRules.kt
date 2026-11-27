/*
 * M9 Box - e-mail and password login
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 */
package com.nextcloud.m9box.login

import com.owncloud.android.lib.common.operations.RemoteOperationResult.ResultCode
import java.util.Locale

enum class M9BoxLoginError {
    INVALID_EMAIL,
    EMPTY_PASSWORD,
    NO_BOX,
    MAINTENANCE,
    ACCOUNT_EXISTS,
    WRONG_PASSWORD,
    TOO_MANY_ATTEMPTS,
    NO_NETWORK,
    PASSWORD_REFUSED
}

/**
 * Rules of the e-mail + password login, kept free of Android types so JVM tests cover them.
 *
 * Every Box answers at box.<domain of the e-mail>, secondary domains included (box.<secondary>
 * is an alias of the main domain's instance), and the Nextcloud user is the full e-mail in
 * lower case.
 */
object M9BoxLoginRules {
    private const val HTTP_UNAUTHORIZED = 401
    private const val HTTP_TOO_MANY_REQUESTS = 429

    private const val LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"

    // ponytail: ASCII domains only; an IDN domain is rejected as invalid, add IDN.toASCII if one shows up
    private val DOMAIN = Regex("^(?:$LABEL\\.)+$LABEL$")

    fun normalizeEmail(raw: String): String = raw.trim().lowercase(Locale.ROOT)

    /** Domain of a normalized e-mail, or null when it is not a usable address. */
    fun domainOf(email: String): String? {
        val at = email.indexOf('@')
        if (at <= 0 || at != email.lastIndexOf('@') || email.any { it.isWhitespace() }) {
            return null
        }
        val domain = email.substring(at + 1)
        return domain.takeIf { it.length <= 253 && DOMAIN.matches(it) }
    }

    fun serverUrl(domain: String): String = "https://box.$domain"

    /**
     * Error of the status.php check made BEFORE the password is sent, or null when the Box can
     * get it. Only a verified HTTPS answer from an installed Nextcloud passes, so the e-mail
     * password never reaches a mistyped domain, a wildcard DNS or a certificate we do not trust.
     */
    fun serverCheckError(code: ResultCode): M9BoxLoginError? = when (code) {
        ResultCode.OK_SSL -> null
        ResultCode.MAINTENANCE_MODE -> M9BoxLoginError.MAINTENANCE
        ResultCode.NO_NETWORK_CONNECTION, ResultCode.TIMEOUT -> M9BoxLoginError.NO_NETWORK
        else -> M9BoxLoginError.NO_BOX
    }

    /** Error of a failed getapppassword call. Two-factor accounts also land on a refusal. */
    fun appPasswordError(httpCode: Int, code: ResultCode): M9BoxLoginError = when {
        httpCode == HTTP_UNAUTHORIZED -> M9BoxLoginError.WRONG_PASSWORD
        httpCode == HTTP_TOO_MANY_REQUESTS -> M9BoxLoginError.TOO_MANY_ATTEMPTS
        code == ResultCode.NO_NETWORK_CONNECTION ||
            code == ResultCode.TIMEOUT ||
            code == ResultCode.HOST_NOT_AVAILABLE ||
            code == ResultCode.WRONG_CONNECTION -> M9BoxLoginError.NO_NETWORK
        else -> M9BoxLoginError.PASSWORD_REFUSED
    }
}
