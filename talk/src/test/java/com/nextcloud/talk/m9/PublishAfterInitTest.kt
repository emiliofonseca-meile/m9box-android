/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PublishAfterInitTest {
    private class Thing {
        @Volatile
        var initialized = false
    }

    @Test
    fun `two threads racing the getter both get a fully built instance and init runs once`() {
        val inits = AtomicInteger()
        val started = CountDownLatch(1)
        val holder = PublishAfterInit(create = { Thing() }, init = {
            inits.incrementAndGet()
            started.countDown()
            Thread.sleep(400) // the slow part of the mount (WebRTC, Room, Dagger)
            it.initialized = true
        })
        val pool = Executors.newFixedThreadPool(2)
        val builder = pool.submit<Thing?> { holder.get() }
        assertEquals(true, started.await(2, TimeUnit.SECONDS))
        // the second thread arrives while the first is inside init(): it must wait, not see a half-built object
        val racer = pool.submit<Boolean> { holder.get()?.initialized }
        assertEquals(true, racer.get(5, TimeUnit.SECONDS))
        assertSame(builder.get(5, TimeUnit.SECONDS), holder.get())
        assertEquals(1, inits.get())
        pool.shutdownNow()
    }

    @Test
    fun `the building thread asking again gets the object in progress`() {
        lateinit var holder: PublishAfterInit<Thing>
        var inner: Thing? = null
        holder = PublishAfterInit(create = { Thing() }, init = { inner = holder.get() })
        val built = holder.get()
        assertSame(built, inner)
    }

    @Test
    fun `a failed init publishes nothing and the next call builds again`() {
        var fail = true
        val holder = PublishAfterInit(create = { Thing() }, init = { if (fail) error("boom") })
        try {
            holder.get()
        } catch (_: IllegalStateException) {
        }
        fail = false
        assertEquals(false, holder.get()?.initialized)
    }

    @Test
    fun `no host means null`() {
        assertEquals(null, PublishAfterInit<Thing>(create = { null }, init = {}).get())
    }
}
