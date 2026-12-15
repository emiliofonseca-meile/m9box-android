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
    fun canAutoJoin(hasCall: Boolean?, consentType: Int, roomConsentRequired: Int): Boolean =
        hasCall == true && consentFree(consentType, roomConsentRequired)

    enum class Decision { NOTHING, AUTO_JOIN, ASK_TO_START }

    /** O que o link faz com a sala: entra na chamada, pergunta se quer iniciar (sem chamada, pode iniciar) ou só abre o chat. */
    fun decide(
        hasCall: Boolean?,
        canStartCall: Boolean,
        inCall: Boolean,
        nativeCalls: Boolean,
        consentType: Int,
        roomConsentRequired: Int
    ): Decision = when {
        !nativeCalls || inCall || hasCall == null || !consentFree(consentType, roomConsentRequired) -> Decision.NOTHING
        hasCall -> Decision.AUTO_JOIN
        canStartCall -> Decision.ASK_TO_START
        else -> Decision.NOTHING
    }

    private fun consentFree(consentType: Int, roomConsentRequired: Int): Boolean = when (consentType) {
        CapabilitiesUtil.RECORDING_CONSENT_NOT_REQUIRED -> true
        CapabilitiesUtil.RECORDING_CONSENT_DEPEND_ON_CONVERSATION -> roomConsentRequired != 1
        else -> false
    }
}
