/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

/**
 * M9: lazy singleton that is visible to other threads only once [init] has finished. Another thread asking while it
 * is being built blocks on the monitor and then gets the complete object, never a half-built one (a push worker
 * racing the mount the app starts at every process start used to get an object whose component was still unset).
 * The graph being built asks again on the building thread (the monitor is re-entrant): it gets the object in
 * progress, which is what the Talk graph needs ([init] itself calls back into sharedApplication).
 */
class PublishAfterInit<T : Any>(private val create: () -> T?, private val init: (T) -> Unit) {
    @Volatile
    private var ready: T? = null

    // guarded by the monitor, so only the building thread ever sees it
    private var building: T? = null

    fun get(): T? = ready ?: synchronized(this) { ready ?: building ?: create()?.also(::build) }

    private fun build(value: T) {
        building = value
        try {
            init(value)
            ready = value
        } finally {
            building = null
        }
    }
}
