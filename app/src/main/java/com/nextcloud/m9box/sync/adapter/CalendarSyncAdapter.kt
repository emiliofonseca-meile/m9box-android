/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Two-way CalDAV sync for the device Calendar provider.
 *   push (v2): local edits flagged DIRTY/DELETED go up first, via CalendarUploader;
 *   pull (v1): the collection is then fetched and reconciled into CalendarContract.
 * Push runs before pull on purpose — the reconcile that follows must already see
 * the server carrying our changes, otherwise it would resurrect stale rows.
 */
package com.nextcloud.m9box.sync.adapter

import android.accounts.Account
import android.app.Service
import android.content.AbstractThreadedSyncAdapter
import android.content.ContentProviderClient
import android.content.Context
import android.content.Intent
import android.content.SyncResult
import android.os.Bundle
import android.util.Log
import com.nextcloud.m9box.calendar.caldav.CalDavClient
import com.nextcloud.m9box.calendar.caldav.CalDavException
import com.nextcloud.m9box.sync.M9BoxSync
import com.nextcloud.m9box.sync.store.AndroidCalendarStore
import com.nextcloud.m9box.sync.upload.CalendarUploader

class CalendarSyncAdapter(context: Context) : AbstractThreadedSyncAdapter(context, true) {

    override fun onPerformSync(
        account: Account,
        extras: Bundle,
        authority: String,
        provider: ContentProviderClient,
        syncResult: SyncResult
    ) {
        val credentials = M9BoxSync.credentials(context, account) ?: run {
            syncResult.stats.numAuthExceptions++
            return
        }
        try {
            val client = CalDavClient(M9BoxSync.okHttp(), credentials.baseUrl, credentials.authHeader, credentials.userId)
            val store = AndroidCalendarStore(context, account)
            val now = System.currentTimeMillis()
            val windowStart = now - PAST_WINDOW_MS
            val windowEnd = now + FUTURE_WINDOW_MS

            // The organizer of the events this phone uploads; a failed lookup fails the sync, which is retried.
            val ownAddress = client.userAddress()
            val uploader = CalendarUploader(context, account, client, ownAddress)

            val calendars = client.discoverCalendars()
            var eventCount = 0
            var pushedCount = 0
            for (calendar in calendars) {
                val calendarId = store.ensureCalendar(calendar, ownAddress)
                if (calendarId <= 0) continue

                // One calendar the server refuses (removed, unshared meanwhile) must not stop the others.
                try {
                    val push = if (calendar.readOnly) null else uploader.push(calendarId, calendar.href)
                    pushedCount += push?.pushed ?: 0
                    syncResult.stats.numInserts += (push?.pushed ?: 0).toLong()

                    val resources = client.listEvents(calendar.href, windowStart, windowEnd)
                    store.syncEvents(
                        calendarId, resources,
                        keepPending = !calendar.readOnly,
                        serverWins = push?.serverWins.orEmpty()
                    )
                    eventCount += resources.size
                    syncResult.stats.numEntries += resources.size.toLong()
                } catch (e: CalDavException) {
                    Log.w(TAG, "Calendar ${calendar.href} skipped (${e.code})", e)
                    // Only a passing failure asks Android to retry soon; a refusal would just back off every sync.
                    if (e.code >= 500 || e.code == 408 || e.code == 429) syncResult.stats.numIoExceptions++
                }
            }
            Log.i(TAG, "sync ok: calendars=${calendars.size} events=$eventCount pushed=$pushedCount")
        } catch (e: Exception) {
            Log.w(TAG, "Calendar sync failed", e)
            syncResult.stats.numIoExceptions++
        }
    }

    companion object {
        private const val TAG = "M9BoxCalendarSync"
        private const val PAST_WINDOW_MS = 30L * 24 * 60 * 60 * 1000        // 30 days back
        private const val FUTURE_WINDOW_MS = 365L * 24 * 60 * 60 * 1000     // 1 year ahead
    }
}

class CalendarSyncService : Service() {
    private val adapter by lazy { CalendarSyncAdapter(applicationContext) }
    override fun onBind(intent: Intent?) = adapter.syncAdapterBinder
}
