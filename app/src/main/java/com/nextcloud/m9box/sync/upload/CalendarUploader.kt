/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Device -> server half of the calendar sync (v2). The CalendarProvider flags
 * every local edit with DIRTY=1 (and DELETED=1 for removals); this class drains
 * those flags into CalDAV:
 *   - new event   -> PUT with If-None-Match: * on a fresh href
 *   - edited      -> PUT with If-Match: <etag> on the existing href
 *   - deleted     -> DELETE with If-Match, then the row is dropped for good
 * A series is always serialized back into ONE resource: master + instance
 * overrides (exception rows) + EXDATE, never separate .ics files.
 */
package com.nextcloud.m9box.sync.upload

import android.accounts.Account
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import android.util.Log
import com.nextcloud.m9box.calendar.caldav.CalDavClient
import com.nextcloud.m9box.calendar.caldav.CalDavException
import com.nextcloud.m9box.calendar.ical.ExceptionDraft
import com.nextcloud.m9box.calendar.ical.ICalMapper
import com.nextcloud.m9box.calendar.ical.events
import com.nextcloud.m9box.calendar.ical.isOverride
import com.nextcloud.m9box.calendar.model.EventDraft
import com.nextcloud.m9box.calendar.model.Reminder
import java.io.IOException
import java.util.TimeZone
import java.util.UUID

/**
 * [ownAddress] is the user's e-mail as the server knows it (calendar-user-address-set): the organizer of every event
 * with guests uploaded from the phone. Null when the account has no e-mail; such events then go up without one.
 */
class CalendarUploader(
    private val context: Context,
    private val account: Account,
    private val client: CalDavClient,
    private val ownAddress: String?
) {

    private val resolver = context.contentResolver

    /**
     * Push every pending local change of one calendar. Must run BEFORE the pull, so the reconcile that follows sees
     * the server already carrying our changes.
     *
     * An event the server refuses never stops the others, nor the pull that comes next. A refusal that retrying
     * cannot fix ([serverWins]) is handed to the pull through [PushResult.serverWins]: the event stays pending until
     * that pull actually reads the calendar, and only then is it replaced by the server's version (or removed, when
     * the server no longer has it). If the pull fails, nothing is lost: the event is retried next time.
     * Any other refusal leaves the event pending.
     */
    fun push(calendarId: Long, calendarHref: String): PushResult {
        var pushed = 0
        val giveUp = HashSet<String>()
        var networkFailures = 0
        for (row in localChanges(calendarId)) {
            try {
                if (pushRow(calendarHref, row)) pushed++
                networkFailures = 0
            } catch (error: CalDavException) {
                networkFailures = 0
                // Deleted on the phone while the upload ran? Then the delete goes up next time; never undo it.
                val wins = serverWins(error.code, uploaded = row.syncId != null && !row.unconfirmed) &&
                    readRow(row.id)?.deleted == false
                Log.w(TAG, "event ${row.id} refused (${error.code}); ${if (wins) "server wins" else "pending"}")
                unclaim(row)
                if (wins) row.syncId?.let { giveUp.add(it) }
            } catch (error: IOException) {
                unclaim(row)
                // One slow event must not stop the rest; two in a row means the connection is gone.
                if (++networkFailures >= 2) throw error
            } catch (error: Exception) {
                // Something on this event we cannot handle, for example a server copy ical4j cannot read.
                Log.w(TAG, "event ${row.id} not pushed; pending", error)
                unclaim(row)
            }
        }
        return PushResult(pushed, giveUp)
    }

    private fun pushRow(calendarHref: String, listed: EventRow): Boolean {
        if (listed.deleted) {
            listed.syncId?.let { href ->
                try {
                    client.deleteResource(href, listed.etag.takeUnless { listed.unconfirmed })
                } catch (error: CalDavException) {
                    // Changed on the server since our last pull. The user still asked for it to go.
                    if (error.code != HTTP_PRECONDITION_FAILED) throw error
                    client.deleteResource(href, ifMatch = null)
                }
            }
            hardDelete(listed.id)
            return true
        }

        // Take the dirty flag BEFORE reading the event. An edit made while the upload runs sets it again, so it goes
        // up on the next run instead of being marked as synced. The claim mark covers a process killed midway.
        claim(listed)
        val row = readRow(listed.id) ?: return false
        if (row.deleted) return pushRow(calendarHref, row)

        val all = exceptionsOf(row)
        val exceptions = all.filter { !it.cancelled }
        // A slot the user cancelled on the device is an EXDATE, not an override.
        val exDates = (row.exDatesMs + all.filter { it.cancelled }.map { it.originalInstanceMs }).distinct()

        // The account name is login@server, not an e-mail: the organizer is the address the server gave us.
        val masterDraft = row.toDraft(
            calendarHref, remindersOf(row.id), uid = row.uid,
            attendees = attendeesOf(row.id), organizerEmail = ownAddress
        )
        val overrides = exceptions.map {
            ExceptionDraft(
                recurrenceIdMs = it.originalInstanceMs,
                draft = it.row.toDraft(
                    calendarHref, remindersOf(it.row.id), uid = row.uid,
                    attendees = attendeesOf(it.row.id), organizerEmail = ownAddress
                )
            )
        }

        val href: String
        val etag: String?
        if (row.syncId != null && !row.unconfirmed) {
            href = row.syncId
            etag = update(href, row.etag, masterDraft, overrides, exDates)
        } else {
            // A new event gets its server name before the upload. If the connection drops after the server saved it
            // but before we hear about it, the retry finds that event instead of creating a second one; and a delete
            // on the phone leaves a tombstone (the provider drops rows without a name), so the copy is removed too.
            // Deleted on the phone before it got a name: the provider dropped the row, there is nothing to upload.
            href = row.syncId ?: assignHref(row.id, calendarHref) ?: return false
            etag = try {
                val ics = ICalMapper.buildSeriesIcs(masterDraft, overrides, exDates)
                client.putResource(href, ics, ifMatch = null, isNew = true)
            } catch (error: CalDavException) {
                if (error.code != HTTP_PRECONDITION_FAILED || row.syncId == null) throw error
                update(href, ifMatch = null, masterDraft, overrides, exDates) // our own earlier upload got there
            }
        }

        markSynced(row.id, href, etag)
        for (exception in exceptions) {
            markSynced(exception.row.id, "$href#${exception.originalInstanceMs}", etag)
        }
        // A deleted instance is now an EXDATE on the server; its tombstone row has done its job.
        for (gone in all.filter { it.row.deleted }) hardDelete(gone.row.id)
        return true
    }

    /**
     * Editing MERGES into the server copy: the device only holds the fields the pull mapped, so a rebuild would drop
     * everything else (STATUS, CATEGORIES, ATTACH, X-*) that the Box carries. A copy we cannot read or a failed read
     * fails the push; it never falls back to a rebuild.
     */
    private fun update(
        href: String,
        ifMatch: String?,
        master: EventDraft,
        overrides: List<ExceptionDraft>,
        exDates: List<Long>
    ): String? {
        val existing = client.getResource(href)
        val readable = runCatching { ICalMapper.parse(existing.ics).events().any { !it.isOverride() } }
            .getOrDefault(false)
        check(readable) { "server copy of $href cannot be read" }
        val ics = ICalMapper.mergeSeriesIntoIcs(existing.ics, master, overrides, exDates, staleOrganizer = account.name)
        // If-Match is the version the phone last pulled: a change made on the server since then wins (412).
        return client.putResource(href, ics, ifMatch = ifMatch ?: existing.etag, isNew = false)
    }

    // --- provider reads ---------------------------------------------------------

    /** Masters and standalone events with pending changes (overrides ride along). */
    private fun localChanges(calendarId: Long): List<EventRow> {
        val rows = ArrayList<EventRow>()
        resolver.query(
            Events.CONTENT_URI.asSyncAdapter(),
            EVENT_COLUMNS,
            "${Events.CALENDAR_ID}=? AND $PENDING" +
                " AND ${Events.ORIGINAL_SYNC_ID} IS NULL AND ${Events.ORIGINAL_ID} IS NULL",
            arrayOf(calendarId.toString()),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) rows.add(cursor.toEventRow())
        }
        // Changing one occurrence only marks that occurrence's row; the whole series goes up as one resource.
        val listed = rows.mapTo(HashSet()) { it.id }
        resolver.query(
            Events.CONTENT_URI.asSyncAdapter(),
            arrayOf(Events.ORIGINAL_ID),
            "${Events.CALENDAR_ID}=? AND $EXCEPTION_PENDING AND ${Events.ORIGINAL_ID} IS NOT NULL",
            arrayOf(calendarId.toString()),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val masterId = cursor.getLong(0)
                if (listed.add(masterId)) readRow(masterId)?.let { rows.add(it) }
            }
        }
        return rows
    }

    private fun readRow(id: Long): EventRow? =
        resolver.query(eventUri(id), EVENT_COLUMNS, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.toEventRow() else null
        }

    /**
     * Instance overrides of [master]. Android links them by ORIGINAL_ID while the
     * master is local-only and by ORIGINAL_SYNC_ID once it has been uploaded, so
     * both have to be matched. Cancelled instances are not overrides — they are
     * EXDATEs, handled by [EventRow.exDatesMs].
     */
    private fun exceptionsOf(master: EventRow): List<ExceptionRow> {
        val selection = StringBuilder("${Events.ORIGINAL_ID}=?")
        val args = arrayListOf(master.id.toString())
        master.syncId?.let {
            selection.append(" OR ${Events.ORIGINAL_SYNC_ID}=?")
            args.add(it)
        }
        val rows = ArrayList<ExceptionRow>()
        resolver.query(
            Events.CONTENT_URI.asSyncAdapter(),
            EVENT_COLUMNS,
            "($selection)",
            args.toTypedArray(),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val row = cursor.toEventRow()
                val original = cursor.getLongOrNull(IDX_ORIGINAL_INSTANCE) ?: continue
                val cancelled = row.deleted || cursor.getIntOrNull(IDX_STATUS) == Events.STATUS_CANCELED
                rows.add(ExceptionRow(row, original, cancelled))
            }
        }
        return rows
    }

    /**
     * Guests the device knows about; empty means "device does not manage them". The user is not a guest: calendar
     * apps list them as the organizer row, under the calendar owner (the account name on older builds).
     */
    private fun attendeesOf(eventId: Long): List<String> {
        val emails = ArrayList<String>()
        resolver.query(
            CalendarContract.Attendees.CONTENT_URI.asSyncAdapter(),
            arrayOf(CalendarContract.Attendees.ATTENDEE_EMAIL, CalendarContract.Attendees.ATTENDEE_RELATIONSHIP),
            "${CalendarContract.Attendees.EVENT_ID}=?",
            arrayOf(eventId.toString()),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val email = cursor.getStringOrNull(0)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val organizerRow = cursor.getIntOrNull(1) == CalendarContract.Attendees.RELATIONSHIP_ORGANIZER
                if (!organizerRow && !isSelf(email, ownAddress, account.name)) emails.add(email)
            }
        }
        return emails.distinctBy { it.lowercase() }
    }

    private fun remindersOf(eventId: Long): List<Reminder> {
        val reminders = ArrayList<Reminder>()
        resolver.query(
            Reminders.CONTENT_URI.asSyncAdapter(),
            arrayOf(Reminders.MINUTES),
            "${Reminders.EVENT_ID}=?",
            arrayOf(eventId.toString()),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val minutes = cursor.getInt(0)
                if (minutes >= 0) reminders.add(Reminder(minutes))
            }
        }
        return reminders
    }

    // --- provider writes --------------------------------------------------------

    private fun markSynced(eventId: Long, syncId: String, etag: String?) {
        val values = ContentValues().apply {
            put(Events._SYNC_ID, syncId)
            put(Events.SYNC_DATA1, etag)
            putNull(UNCONFIRMED)
            putNull(CLAIMED)
            // DIRTY is left alone: the claim cleared it, and an edit made during the upload set it again.
        }
        resolver.update(eventUri(eventId), values, null, null)
    }

    private fun assignHref(eventId: Long, calendarHref: String): String? {
        val href = "${calendarHref.trimEnd('/')}/${UUID.randomUUID()}.ics"
        val values = ContentValues().apply {
            put(Events._SYNC_ID, href)
            put(UNCONFIRMED, "1")
        }
        return href.takeIf { resolver.update(eventUri(eventId), values, null, null) == 1 }
    }

    /** The series is one resource on the server, so the master and its exception rows are claimed together. */
    private fun claim(master: EventRow) {
        val values = ContentValues().apply {
            put(Events.DIRTY, 0)
            put(CLAIMED, "1")
        }
        resolver.update(eventUri(master.id), values, null, null)
        for (exception in exceptionsOf(master)) resolver.update(eventUri(exception.row.id), values, null, null)
    }

    /** Upload failed: the event stays pending. The whole series goes up again next time, exceptions included. */
    private fun unclaim(row: EventRow) {
        if (row.deleted) return
        resolver.update(
            eventUri(row.id),
            ContentValues().apply {
                put(Events.DIRTY, 1)
                putNull(CLAIMED)
            },
            null, null
        )
        val released = ContentValues().apply { putNull(CLAIMED) }
        for (exception in exceptionsOf(row)) resolver.update(eventUri(exception.row.id), released, null, null)
    }

    /** Removes the tombstone row and its exception rows; DELETED rows survive an ordinary delete otherwise. */
    private fun hardDelete(eventId: Long) {
        resolver.delete(eventUri(eventId), null, null)
        resolver.delete(
            Events.CONTENT_URI.asSyncAdapter(), "${Events.ORIGINAL_ID}=?", arrayOf(eventId.toString())
        )
    }

    private fun eventUri(id: Long): Uri =
        ContentUris.withAppendedId(Events.CONTENT_URI, id).asSyncAdapter()

    private fun Uri.asSyncAdapter(): Uri = buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME, account.name)
        .appendQueryParameter(Calendars.ACCOUNT_TYPE, account.type)
        .build()

    // --- row mapping ------------------------------------------------------------

    private fun android.database.Cursor.toEventRow(): EventRow {
        val allDay = getInt(IDX_ALL_DAY) == 1
        val start = getLong(IDX_DTSTART)
        val rrule = getStringOrNull(IDX_RRULE)
        val duration = getStringOrNull(IDX_DURATION)
        val end = getLongOrNull(IDX_DTEND)
            ?: (start + (duration?.let { parseDurationMs(it) } ?: if (allDay) DAY_MS else HOUR_MS))
        return EventRow(
            id = getLong(IDX_ID),
            uid = getStringOrNull(IDX_UID),
            syncId = getStringOrNull(IDX_SYNC_ID),
            unconfirmed = getStringOrNull(IDX_UNCONFIRMED) != null,
            etag = getStringOrNull(IDX_ETAG),
            deleted = getInt(IDX_DELETED) == 1,
            title = getStringOrNull(IDX_TITLE).orEmpty(),
            description = getStringOrNull(IDX_DESCRIPTION),
            location = getStringOrNull(IDX_LOCATION),
            start = start,
            end = end,
            allDay = allDay,
            timeZoneId = getStringOrNull(IDX_TIMEZONE) ?: TimeZone.getDefault().id,
            rrule = rrule,
            exDatesMs = parseExDates(getStringOrNull(IDX_EXDATE), getStringOrNull(IDX_TIMEZONE))
        )
    }

    private fun android.database.Cursor.getStringOrNull(index: Int): String? =
        if (isNull(index)) null else getString(index)

    private fun android.database.Cursor.getLongOrNull(index: Int): Long? =
        if (isNull(index)) null else getLong(index)

    private fun android.database.Cursor.getIntOrNull(index: Int): Int? =
        if (isNull(index)) null else getInt(index)

    companion object {
        private const val TAG = "M9BoxCalendarPush"
        private const val HTTP_PRECONDITION_FAILED = 412

        /** Set on a new event between getting its server name and the server confirming the first upload. */
        const val UNCONFIRMED = Events.SYNC_DATA2

        /** Set while an upload of the event runs; still set after a crash, so the event stays pending. */
        const val CLAIMED = Events.SYNC_DATA3

        /** An exception row (one changed occurrence) waiting for its series to go up. */
        val EXCEPTION_PENDING = "(${Events.DIRTY}=1 OR ${Events.DELETED}=1 OR $CLAIMED IS NOT NULL)"

        /** Masters with something to upload, or with an upload whose answer never came. */
        val PENDING = "(${Events.DIRTY}=1 OR ${Events.DELETED}=1 OR $CLAIMED IS NOT NULL OR $UNCONFIRMED IS NOT NULL)"
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        private const val HOUR_MS = 60 * 60 * 1000L

        private val EVENT_COLUMNS = arrayOf(
            Events._ID,
            Events._SYNC_ID,
            Events.SYNC_DATA1,
            Events.DELETED,
            Events.TITLE,
            Events.DESCRIPTION,
            Events.EVENT_LOCATION,
            Events.DTSTART,
            Events.DTEND,
            Events.DURATION,
            Events.ALL_DAY,
            Events.EVENT_TIMEZONE,
            Events.RRULE,
            Events.EXDATE,
            Events.ORIGINAL_INSTANCE_TIME,
            Events.UID_2445,
            Events.STATUS,
            UNCONFIRMED
        )

        private const val IDX_ID = 0
        private const val IDX_SYNC_ID = 1
        private const val IDX_ETAG = 2
        private const val IDX_DELETED = 3
        private const val IDX_TITLE = 4
        private const val IDX_DESCRIPTION = 5
        private const val IDX_LOCATION = 6
        private const val IDX_DTSTART = 7
        private const val IDX_DTEND = 8
        private const val IDX_DURATION = 9
        private const val IDX_ALL_DAY = 10
        private const val IDX_TIMEZONE = 11
        private const val IDX_RRULE = 12
        private const val IDX_EXDATE = 13
        private const val IDX_ORIGINAL_INSTANCE = 14
        private const val IDX_UID = 15
        private const val IDX_STATUS = 16
        private const val IDX_UNCONFIRMED = 17
    }
}

/** One CalendarProvider event row, provider types already normalized. */
data class EventRow(
    val id: Long,
    val uid: String?,
    val syncId: String?,
    val unconfirmed: Boolean,
    val etag: String?,
    val deleted: Boolean,
    val title: String,
    val description: String?,
    val location: String?,
    val start: Long,
    val end: Long,
    val allDay: Boolean,
    val timeZoneId: String,
    val rrule: String?,
    val exDatesMs: List<Long>
) {
    /**
     * Guests added on the device are pushed as ATTENDEE, which makes the server
     * send the iMIP invitations. [organizerEmail] must be the account owner, or
     * the invite goes out from the wrong identity.
     */
    fun toDraft(
        calendarHref: String,
        reminders: List<Reminder>,
        uid: String?,
        attendees: List<String> = emptyList(),
        organizerEmail: String? = null
    ): EventDraft = EventDraft(
        uid = uid,
        calendarHref = calendarHref,
        resourceHref = syncId,
        etag = etag,
        summary = title,
        location = location,
        description = description,
        start = start,
        end = end,
        allDay = allDay,
        timeZoneId = timeZoneId,
        rrule = rrule,
        reminders = reminders,
        attendees = attendees,
        organizerEmail = organizerEmail
    )
}

/**
 * An instance override plus the master slot (RECURRENCE-ID) it replaces.
 * [cancelled] marks a slot the user removed on the device: that is an EXDATE on
 * the master, not an override to upload.
 */
data class ExceptionRow(val row: EventRow, val originalInstanceMs: Long, val cancelled: Boolean)

/** What one push did: how many events went up, and which refused ones the pull should replace by the server copy. */
data class PushResult(val pushed: Int, val serverWins: Set<String>)

/** Whether [email] is the user: their e-mail, or the account name older builds put in its place. */
internal fun isSelf(email: String, ownAddress: String?, accountName: String): Boolean =
    email.equals(accountName, ignoreCase = true) || (ownAddress != null && email.equals(ownAddress, ignoreCase = true))

/**
 * Whether a refused upload is given up in favour of the server copy. Only for an event already on the server: a new
 * one would otherwise vanish from the phone. 403 = no permission, 404 = deleted on the server, 412 = changed there
 * since our last pull. Anything else is retried on the next run, including 400/415: those may come from a bug in our
 * own serializer, and dropping the user's edit over it would hide the bug.
 */
internal fun serverWins(code: Int, uploaded: Boolean): Boolean = uploaded && code in SERVER_WINS_CODES

private val SERVER_WINS_CODES = setOf(403, 404, 412)
