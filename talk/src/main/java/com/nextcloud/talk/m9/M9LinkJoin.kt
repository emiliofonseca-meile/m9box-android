/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import com.nextcloud.talk.utils.CapabilitiesUtil

/** Entrada automática numa chamada vinda de link: só com chamada em andamento e SEM consentimento de gravação. */
object M9LinkJoin {
    /**
     * @param consentType [CapabilitiesUtil.getRecordingConsentType] (0 não exige, 1 exige sempre, 2 depende da sala)
     * @param roomConsentRequired `recordingConsentRequired` da sala (1 = exige)
     */
    fun canAutoJoin(hasCall: Boolean?, consentType: Int, roomConsentRequired: Int): Boolean {
        if (hasCall != true) return false
        return when (consentType) {
            CapabilitiesUtil.RECORDING_CONSENT_NOT_REQUIRED -> true
            CapabilitiesUtil.RECORDING_CONSENT_DEPEND_ON_CONVERSATION -> roomConsentRequired != 1
            else -> false
        }
    }
}
