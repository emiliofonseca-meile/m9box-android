/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M9HostMeetingLinkTest {
    private fun link(path: String, scheme: String = "https", host: String = "reuniao.m9.network") =
        M9Host.isMeetingLink(scheme, host, path)

    @Test
    fun onlyTheShapeTheFilterResolvesGoesToTheApp() {
        assertTrue(link("/box.cliente.example/call/abcd1234"))
        assertTrue(M9Host.isMeetingLink("HTTPS", "Reuniao.M9.Network", "/box.cliente.example/call/abcd1234"))
        // the filter would not resolve these: setPackage would throw ActivityNotFoundException
        assertFalse(link("/"))
        assertFalse(link("/qualquer/coisa"))
        assertFalse(link("/a/b/call/abcd1234"))
        assertFalse(link("/call/abcd1234"))
        assertFalse(link("/box.cliente.example/call/abcd1234", scheme = "http"))
        assertFalse(link("/box.cliente.example/call/abcd1234", host = "box.cliente.example"))
        assertFalse(M9Host.isMeetingLink(null, null, null))
    }
}
