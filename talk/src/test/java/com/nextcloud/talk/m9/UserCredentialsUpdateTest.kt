/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import com.nextcloud.talk.data.user.UsersRepository
import com.nextcloud.talk.users.UserManager
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy

class UserCredentialsUpdateTest {
    @Test
    fun passwordRewriteTouchesOnlyTheCredentialsNeverTheWholeRow() {
        val calls = mutableListOf<String>()
        val repo = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(UsersRepository::class.java)) { _, method, args ->
            calls += method.name
            if (method.name == "updateCredentials") assertEquals(listOf<Any?>(7L, "pw", "Name"), args.toList())
            1
        } as UsersRepository

        UserManager(repo).updateCredentials(7L, "pw", "Name")

        // updateUser (a whole-row write) would put a stale `current` flag back
        assertEquals(listOf("updateCredentials"), calls)
    }
}

class UserPartialWritesTest {
    @Test
    fun workersWriteOnlyTheirColumnsNeverTheWholeRow() {
        val calls = mutableListOf<String>()
        val repo = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(UsersRepository::class.java)) { _, method, _ ->
            calls += method.name
            1
        } as UsersRepository
        val manager = UserManager(repo)
        val user = com.nextcloud.talk.data.user.model.User(id = 3L, baseUrl = "https://x")

        manager.updateCapabilities(user)
        manager.updateExternalSignaling(user)

        // updateUser/insertUser would restore a stale `current` flag and password
        assertEquals(listOf("updateCapabilities", "updateExternalSignaling"), calls)
    }
}
