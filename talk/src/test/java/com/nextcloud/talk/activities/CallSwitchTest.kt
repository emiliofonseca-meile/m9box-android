/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.activities

import com.nextcloud.talk.api.NcApi
import com.nextcloud.talk.conversationinfo.viewmodel.ConversationInfoViewModel
import com.nextcloud.talk.models.json.autocomplete.AutocompleteUser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.http.Field

class CallSwitchTest {
    @Test
    fun followsASwitchToAnotherRoomOnce() {
        assertTrue(CallActivity.shouldSwitchTo("old", "", "new", leaving = false))
        assertFalse(CallActivity.shouldSwitchTo("old", "new", "new", leaving = false))
        assertFalse(CallActivity.shouldSwitchTo("old", "", "old", leaving = false))
        assertFalse(CallActivity.shouldSwitchTo("old", "", "", leaving = false))
        assertFalse(CallActivity.shouldSwitchTo("old", "", "new", leaving = true))
    }

    @Test
    fun aGrownOneToOneRingsTheNewPersonButNotTheOldPeer() {
        assertEquals(Pair(false, listOf("iuri")), CallActivity.switchJoinParams(true, "iuri"))
    }

    @Test
    fun anyOtherSwitchIsSilent() {
        assertEquals(Pair(true, emptyList<String>()), CallActivity.switchJoinParams(false, "iuri"))
        assertEquals(Pair(true, emptyList<String>()), CallActivity.switchJoinParams(true, null))
        assertEquals(Pair(true, emptyList<String>()), CallActivity.switchJoinParams(true, " "))
    }

    @Test
    fun joinCallSendsSilentForAsARepeatedFormField() {
        val m = NcApi::class.java.methods.first { it.name == "joinCall" }
        val fields = m.parameterAnnotations.flatMap { it.toList() }.filterIsInstance<Field>().map { it.value }
        assertEquals(listOf("flags", "silent", "recordingConsent", "silentFor[]"), fields)
    }

    @Test
    fun extendRoomBodyIsTheExtendedConversationOfTheOldToken() {
        val body = ConversationInfoViewModel.buildExtendRoomBody(
            listOf("Ana", "Iuri"),
            listOf(AutocompleteUser("iuri", "Iuri", "users"), AutocompleteUser("bia", "Bia", "users")),
            "oldtok"
        )
        assertEquals("extended_conversation", body.objectType)
        assertEquals("oldtok", body.objectId)
        assertEquals("2", body.roomType)
        assertEquals(listOf("iuri", "bia"), body.participants!!.users)
    }

    @Test
    fun pickedPeopleAreSortedBySourceForTheGroupWorker() {
        val g = CallActivity.groupAddPeople(
            listOf(
                AutocompleteUser("ana", "Ana", "users"),
                AutocompleteUser("devs", "Devs", "groups"),
                AutocompleteUser("x@y.z", "X", "emails"),
                AutocompleteUser("c1", "C", "circles"),
                AutocompleteUser("bia", "Bia", null)
            )
        )
        assertEquals(listOf("ana", "bia"), g.users.toList())
        assertEquals(listOf("devs"), g.groups.toList())
        assertEquals(listOf("x@y.z"), g.emails.toList())
        assertEquals(listOf("c1"), g.circles.toList())
    }
}
