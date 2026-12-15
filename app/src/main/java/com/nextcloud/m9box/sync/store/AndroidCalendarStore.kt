/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Writes CalDAV VEVENTs into the device Calendar provider (CalendarContract) so
 * they appear in the phone's native Calendar app. We store the MASTER event with
 * its RRULE/EXDATE and let Android expand recurrence itself (never pre-expanded
 * occurrences). RECURRENCE-ID overrides become exception rows related to the
 * master via ORIGINAL_SYNC_ID + ORIGINAL_INSTANCE_TIME.
 *
 * Scope: server -> device. The opposite direction lives in CalendarUploader.
 * Only the fields mapped here survive a round trip: anything else in the VEVENT
 * (ATTENDEE, ORGANIZER, STATUS, CATEGORIES, ATTACH, X-* extensions) is not read
 * into the provider and is therefore dropped when the device pushes an edit back.
 */
package com.nextcloud.m9box.sync.store

import android.accounts.Account
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import com.nextcloud.m9box.calendar.model.CalendarCollection
import com.nextcloud.m9box.calendar.model.RemoteResource
import com.nextcloud.m9box.calendar.ical.events
import com.nextcloud.m9box.calendar.ical.isDateOnly
import com.nextcloud.m9box.calendar.ical.isOverride
import com.nextcloud.m9box.calendar.ical.propValue
import com.nextcloud.m9box.calendar.ical.providerZoneId
import com.nextcloud.m9box.calendar.ical.temporal
import com.nextcloud.m9box.calendar.ical.toEpochMs
import com.nextcloud.m9box.calendar.ical.uidValue
import com.nextcloud.m9box.sync.upload.CalendarUploader
import net.fortuna.ical4j.data.CalendarBuilder
import net.fortuna.ical4j.model.Property
import net.fortuna.ical4j.model.TimeZoneRegistryFactory
import net.fortuna.ical4j.model.component.VEvent
import net.fortuna.ical4j.model.property.DateListProperty
import net.fortuna.ical4j.util.CompatibilityHints
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class AndroidCalendarStore(private val context: Context, private val account: Account) {

    private val resolver = context.contentResolver
    private val registry = TimeZoneRegistryFactory.getInstance().createRegistry()

    init {
        CompatibilityHints.setHintEnabled(CompatibilityHints.KEY_RELAXED_PARSING, true)
        CompatibilityHints.setHintEnabled(CompatibilityHints.KEY_RELAXED_UNFOLDING, true)
        CompatibilityHints.setHintEnabled(CompatibilityHints.KEY_RELAXED_VALIDATION, true)
    }

    /**
     * Ensure a device calendar exists for this CalDAV collection; return its id. [ownAddress] is the user's e-mail:
     * calendar apps take the calendar's owner as "me", for the organizer and the attendee they add for the user.
     */
    fun ensureCalendar(collection: CalendarCollection, ownAddress: String?): Long {
        resolver.query(
            Calendars.CONTENT_URI.asSyncAdapter(),
            arrayOf(Calendars._ID, Calendars.OWNER_ACCOUNT),
            "${Calendars.ACCOUNT_NAME}=? AND ${Calendars.ACCOUNT_TYPE}=? AND ${Calendars._SYNC_ID}=?",
            arrayOf(account.name, account.type, collection.href),
            null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use
            val id = cursor.getLong(0)
            val owner = if (cursor.isNull(1)) null else cursor.getString(1)
            if (ownAddress != null && owner != ownAddress) changeOwner(id, owner, ownAddress)
            return id
        }

        val values = ContentValues().apply {
            put(Calendars.ACCOUNT_NAME, account.name)
            put(Calendars.ACCOUNT_TYPE, account.type)
            put(Calendars._SYNC_ID, collection.href)
            put(Calendars.NAME, collection.href)
            put(Calendars.CALENDAR_DISPLAY_NAME, collection.displayName)
            put(Calendars.CALENDAR_COLOR, collection.color ?: DEFAULT_COLOR)
            put(
                Calendars.CALENDAR_ACCESS_LEVEL,
                if (collection.readOnly) Calendars.CAL_ACCESS_READ else Calendars.CAL_ACCESS_OWNER
            )
            put(Calendars.OWNER_ACCOUNT, ownAddress ?: account.name)
            put(Calendars.SYNC_EVENTS, 1)
            put(Calendars.VISIBLE, 1)
            put(Calendars.CALENDAR_TIME_ZONE, TimeZone.getDefault().id)
        }
        val uri = resolver.insert(Calendars.CONTENT_URI.asSyncAdapter(), values)
        return uri?.let { ContentUris.parseId(it) } ?: -1L
    }

    /**
     * Older builds used the account name as the owner, which is not an e-mail. Events that kept it as their organizer
     * move along, or the calendar app would no longer see the user as their organizer.
     */
    private fun changeOwner(calendarId: Long, oldOwner: String?, ownAddress: String) {
        resolver.update(
            ContentUris.withAppendedId(Calendars.CONTENT_URI, calendarId).asSyncAdapter(),
            ContentValues().apply { put(Calendars.OWNER_ACCOUNT, ownAddress) },
            null, null
        )
        if (oldOwner == null) return
        resolver.update(
            Events.CONTENT_URI.asSyncAdapter(),
            ContentValues().apply { put(Events.ORGANIZER, ownAddress) },
            "${Events.CALENDAR_ID}=? AND ${Events.ORGANIZER}=?",
            arrayOf(calendarId.toString(), oldOwner)
        )
    }

    /**
     * Reconcile the calendar's events with [resources]: upsert each returned
     * resource and delete local events whose _SYNC_ID no longer appears on the
     * server. Callers pass the full set that overlaps the sync window.
     *
     * Events the push left pending are not touched, or the pull would undo an edit
     * the server has not received yet; except [serverWins], the ones the server
     * refused for good, which now take the server's version. Pass [keepPending] =
     * false for a read-only calendar: nothing is ever pushed there, so the server's
     * version always wins.
     */
    fun syncEvents(
        calendarId: Long,
        resources: List<RemoteResource>,
        keepPending: Boolean = true,
        serverWins: Set<String> = emptySet()
    ) {
        val pending = if (keepPending) pendingHrefs(calendarId) - serverWins else emptySet()
        val serverHrefs = resources.map { it.href }.toHashSet()
        // An event can turn pending while this runs (the user edits it meanwhile): each delete checks again.
        deleteMissing(calendarId, serverHrefs + pending, if (keepPending) serverWins else null)
        for (resource in resources) {
            if (resource.href in pending) continue
            if (keepPending && resource.href !in serverWins && isPending(calendarId, resource.href)) continue
            upsertResource(calendarId, resource)
        }
    }

    private fun isPending(calendarId: Long, href: String): Boolean =
        resolver.query(
            Events.CONTENT_URI.asSyncAdapter(),
            arrayOf(Events._ID),
            "${Events.CALENDAR_ID}=? AND ((${Events._SYNC_ID}=? AND ${CalendarUploader.PENDING})" +
                " OR (${Events.ORIGINAL_SYNC_ID}=? AND ${CalendarUploader.EXCEPTION_PENDING}))",
            arrayOf(calendarId.toString(), href, href),
            null
        )?.use { it.moveToFirst() } ?: false

    /** Server names of the events waiting for an upload, including a new event whose upload was never confirmed. */
    private fun pendingHrefs(calendarId: Long): Set<String> {
        val hrefs = HashSet<String>()
        resolver.query(
            Events.CONTENT_URI.asSyncAdapter(),
            arrayOf(Events._SYNC_ID),
            "${Events.CALENDAR_ID}=? AND ${CalendarUploader.PENDING}" +
                " AND ${Events.ORIGINAL_SYNC_ID} IS NULL AND ${Events.ORIGINAL_ID} IS NULL",
            arrayOf(calendarId.toString()),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) cursor.getString(0)?.let { hrefs.add(it) }
        }
        // A series with one changed occurrence is pending as a whole.
        resolver.query(
            Events.CONTENT_URI.asSyncAdapter(),
            arrayOf(Events.ORIGINAL_SYNC_ID),
            "${Events.CALENDAR_ID}=? AND ${CalendarUploader.EXCEPTION_PENDING}" +
                " AND ${Events.ORIGINAL_SYNC_ID} IS NOT NULL",
            arrayOf(calendarId.toString()),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) cursor.getString(0)?.let { hrefs.add(it) }
        }
        return hrefs
    }

    /** [force] = hrefs deleted even if pending (server wins); null = no pending check at all (read-only calendar). */
    private fun deleteMissing(calendarId: Long, keepHrefs: Set<String>, force: Set<String>?) {
        resolver.query(
            Events.CONTENT_URI.asSyncAdapter(),
            arrayOf(Events._ID, Events._SYNC_ID),
            "${Events.CALENDAR_ID}=? AND ${Events.ORIGINAL_SYNC_ID} IS NULL",
            arrayOf(calendarId.toString()),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val syncId = cursor.getString(1) ?: continue
                if (syncId !in keepHrefs) {
                    val guard = if (force == null || syncId in force) "" else " AND NOT ${CalendarUploader.PENDING}"
                    val gone = resolver.delete(
                        Events.CONTENT_URI.asSyncAdapter(),
                        "${Events._ID}=?$guard",
                        arrayOf(cursor.getLong(0).toString())
                    )
                    // Exception rows carry their own name (href#instant); they go with the master.
                    if (gone > 0) {
                        resolver.delete(
                            Events.CONTENT_URI.asSyncAdapter(),
                            "${Events.CALENDAR_ID}=? AND ${Events._SYNC_ID} LIKE ?",
                            arrayOf(calendarId.toString(), "$syncId#%")
                        )
                    }
                }
            }
        }
    }

    private fun upsertResource(calendarId: Long, resource: RemoteResource) {
        val cal = runCatching {
            CalendarBuilder(registry).build(
                ByteArrayInputStream(resource.ics.toByteArray(StandardCharsets.UTF_8))
            )
        }.getOrNull() ?: return
        val vevents = cal.events()
        val master = vevents.firstOrNull { !it.isOverride() } ?: return

        // Replace the whole resource: delete master (its exceptions/reminders
        // cascade) then re-insert from scratch — simplest correct upsert.
        deleteBySyncId(calendarId, resource.href)

        val masterId = insertEvent(calendarId, master, resource, syncId = resource.href, original = null)
        if (masterId > 0) insertReminders(masterId, master)

        for (exception in vevents.filter { it.isOverride() }) {
            val recMs = exception.temporal(Property.RECURRENCE_ID)?.toEpochMs() ?: continue
            val exId = insertEvent(
                calendarId, exception, resource,
                syncId = "${resource.href}#$recMs",
                original = OriginalRef(resource.href, recMs, master.temporal(Property.DTSTART)?.isDateOnly() == true)
            )
            if (exId > 0) insertReminders(exId, exception)
        }
    }

    private data class OriginalRef(val syncId: String, val instanceMs: Long, val allDay: Boolean)

    private fun insertEvent(
        calendarId: Long,
        event: VEvent,
        resource: RemoteResource,
        syncId: String,
        original: OriginalRef?
    ): Long {
        val startDate = event.temporal(Property.DTSTART) ?: return -1
        val allDay = startDate.isDateOnly()
        val startMs = startDate.toEpochMs()
        val rrule = event.propValue(Property.RRULE)
        val endMs = event.temporal(Property.DTEND)?.toEpochMs()
            ?: (startMs + if (allDay) DAY_MS else HOUR_MS)

        val values = ContentValues().apply {
            put(Events.CALENDAR_ID, calendarId)
            put(Events._SYNC_ID, syncId)
            put(Events.SYNC_DATA1, resource.etag)
            put(Events.DIRTY, 0)
            // Keep the iCalendar UID: the device -> server push has to PUT the
            // series back under the SAME UID, or the server rejects/duplicates it.
            event.uidValue()?.let { put(Events.UID_2445, it) }
            put(Events.TITLE, event.propValue(Property.SUMMARY) ?: "")
            event.propValue(Property.DESCRIPTION)?.let { put(Events.DESCRIPTION, it) }
            event.propValue(Property.LOCATION)?.let { put(Events.EVENT_LOCATION, it) }
            put(Events.DTSTART, startMs)
            put(Events.ALL_DAY, if (allDay) 1 else 0)
            put(Events.EVENT_TIMEZONE, if (allDay) "UTC" else tzId(startDate))

            if (rrule != null) {
                // Recurring events use DURATION, not DTEND (CalendarProvider rule).
                put(Events.RRULE, rrule)
                put(Events.DURATION, durationOf(endMs - startMs, allDay))
                exDateOf(event)?.let { put(Events.EXDATE, it) }
            } else {
                put(Events.DTEND, endMs)
                if (!allDay) put(Events.EVENT_END_TIMEZONE, tzId(startDate))
            }

            if (original != null) {
                put(Events.ORIGINAL_SYNC_ID, original.syncId)
                put(Events.ORIGINAL_INSTANCE_TIME, original.instanceMs)
                put(Events.ORIGINAL_ALL_DAY, if (original.allDay) 1 else 0)
            }
        }
        val uri = resolver.insert(Events.CONTENT_URI.asSyncAdapter(), values)
        return uri?.let { ContentUris.parseId(it) } ?: -1
    }

    private fun insertReminders(eventId: Long, event: VEvent) {
        for (minutes in reminderMinutes(event)) {
            val values = ContentValues().apply {
                put(Reminders.EVENT_ID, eventId)
                put(Reminders.METHOD, Reminders.METHOD_ALERT)
                put(Reminders.MINUTES, minutes)
            }
            resolver.insert(Reminders.CONTENT_URI.asSyncAdapter(), values)
        }
    }

    private fun deleteBySyncId(calendarId: Long, href: String) {
        // Delete the master (Android cascades exceptions that reference it) and
        // any stragglers whose _SYNC_ID is derived from this resource.
        resolver.delete(
            Events.CONTENT_URI.asSyncAdapter(),
            "${Events.CALENDAR_ID}=? AND (${Events._SYNC_ID}=? OR ${Events._SYNC_ID} LIKE ?)",
            arrayOf(calendarId.toString(), href, "$href#%")
        )
    }

    // --- helpers ---------------------------------------------------------------

    private fun tzId(date: java.time.temporal.Temporal): String = date.providerZoneId()

    private fun durationOf(deltaMs: Long, allDay: Boolean): String {
        if (allDay) {
            val days = (deltaMs / DAY_MS).coerceAtLeast(1)
            return "P${days}D"
        }
        val seconds = (deltaMs / 1000).coerceAtLeast(0)
        return "PT${seconds}S"
    }

    private fun exDateOf(event: VEvent): String? {
        val stamps = ArrayList<String>()
        for (property in event.getProperties<Property>()) {
            if (property is DateListProperty<*> && property.name.equals(Property.EXDATE, ignoreCase = true)) {
                for (date in property.dates) stamps.add(utcStamp(date.toEpochMs()))
            }
        }
        return if (stamps.isEmpty()) null else stamps.joinToString(",")
    }

    private fun reminderMinutes(event: VEvent): List<Int> {
        val out = ArrayList<Int>()
        for (alarm in event.alarms) {
            val trigger = alarm.propValue(Property.TRIGGER) ?: continue
            parseTriggerMinutes(trigger)?.let { out.add(it) }
        }
        return out
    }

    /** Parse an ISO-8601 duration TRIGGER (e.g. "-PT15M", "-P1D") to minutes-before. */
    private fun parseTriggerMinutes(raw: String): Int? {
        val value = raw.trim()
        val negative = value.startsWith("-")
        val body = value.trimStart('-', '+')
        if (!body.startsWith("P")) return null
        var minutes = 0L
        val timePart = body.substringAfter('T', "")
        val datePart = body.removePrefix("P").substringBefore('T')
        Regex("(\\d+)D").find(datePart)?.let { minutes += it.groupValues[1].toLong() * 24 * 60 }
        Regex("(\\d+)W").find(datePart)?.let { minutes += it.groupValues[1].toLong() * 7 * 24 * 60 }
        Regex("(\\d+)H").find(timePart)?.let { minutes += it.groupValues[1].toLong() * 60 }
        Regex("(\\d+)M").find(timePart)?.let { minutes += it.groupValues[1].toLong() }
        val result = minutes.toInt()
        // "minutes before" is positive in CalendarProvider; a negative trigger
        // (before start) maps to a positive reminder.
        return if (negative || result == 0) result else -result
    }

    private fun utcStamp(millis: Long): String {
        val f = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(java.util.Date(millis))
    }

    private fun eventUri(id: Long): Uri =
        ContentUris.withAppendedId(Events.CONTENT_URI, id).asSyncAdapter()

    private fun Uri.asSyncAdapter(): Uri = buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME, account.name)
        .appendQueryParameter(Calendars.ACCOUNT_TYPE, account.type)
        .build()

    companion object {
        private const val HOUR_MS = 3_600_000L
        private const val DAY_MS = 86_400_000L
        private const val DEFAULT_COLOR = 0xFF0082C9.toInt()
    }
}
