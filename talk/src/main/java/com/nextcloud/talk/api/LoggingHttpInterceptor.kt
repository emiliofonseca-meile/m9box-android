/*
 * Nextcloud Talk - Android Client
 *
 * SPDX-FileCopyrightText: 2026 Nextcloud GmbH and Nextcloud contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.api

import com.nextcloud.talk.logger.Logger
import com.nextcloud.talk.logger.LogsRepository
import okhttp3.Interceptor
import okhttp3.Response
import javax.inject.Inject

/**
 * M9: upstream logs every HTTP exchange (headers redacted, bodies in full) into the app log when the
 * log level is DEBUG. Conversas keeps the class, so the Dagger graph is unchanged, but it logs nothing:
 * message bodies and URLs with tokens must not land in a file (design risk 8).
 */
@Suppress("UnusedPrivateProperty")
class LoggingHttpInterceptor @Inject constructor(
    private val logger: Logger,
    private val logsRepository: LogsRepository
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(chain.request())
}
