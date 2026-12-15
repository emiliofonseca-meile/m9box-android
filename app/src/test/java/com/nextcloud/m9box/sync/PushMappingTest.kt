/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Covers the pure half of the device -> server push: the provider format parsers
 * and the vCard/ICS serializers. These are what decide whether an event created
 * on the phone reaches the Box intact.
 */
package com.nextcloud.m9box.sync

import com.nextcloud.m9box.calendar.caldav.MultiStatusParser
import com.nextcloud.m9box.calendar.ical.ExceptionDraft
import com.nextcloud.m9box.calendar.ical.ICalMapper
import com.nextcloud.m9box.calendar.model.EventDraft
import com.nextcloud.m9box.calendar.model.Reminder
import com.nextcloud.m9box.sync.upload.AndroidEmailType
import com.nextcloud.m9box.sync.upload.AndroidPhoneType
import com.nextcloud.m9box.sync.upload.LocalContact
import com.nextcloud.m9box.sync.upload.LocalEmail
import com.nextcloud.m9box.sync.upload.LocalPhone
import com.nextcloud.m9box.sync.upload.VCardBuilder
import com.nextcloud.m9box.sync.upload.isSelf
import com.nextcloud.m9box.sync.upload.parseDurationMs
import com.nextcloud.m9box.sync.upload.parseExDates
import com.nextcloud.m9box.sync.upload.serverWins
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class PushMappingTest {

    // --- refused uploads ---------------------------------------------------------

    @Test
    fun `a refusal that retrying cannot fix gives the server copy the win`() {
        for (code in listOf(403, 404, 412)) assertTrue("$code", serverWins(code, uploaded = true))
    }

    @Test
    fun `any other refusal leaves the change pending`() {
        for (code in listOf(400, 401, 408, 409, 415, 423, 429, 500, 502, 503, 507)) {
            assertFalse("$code", serverWins(code, uploaded = true))
        }
    }

    @Test
    fun `an event never uploaded stays on the phone whatever the server says`() {
        for (code in listOf(400, 403, 404, 412, 415, 500)) assertFalse("$code", serverWins(code, uploaded = false))
    }

    // --- DURATION --------------------------------------------------------------

    @Test
    fun `parses the durations the CalendarProvider emits`() {
        assertEquals(60 * 60 * 1000L, parseDurationMs("PT1H"))
        assertEquals(90 * 60 * 1000L, parseDurationMs("PT1H30M"))
        assertEquals(24 * 60 * 60 * 1000L, parseDurationMs("P1D"))
        assertEquals(7 * 24 * 60 * 60 * 1000L, parseDurationMs("P1W"))
        assertEquals(45 * 1000L, parseDurationMs("PT45S"))
    }

    @Test
    fun `unparseable duration yields zero so the caller can default`() {
        assertEquals(0L, parseDurationMs("banana"))
        assertEquals(0L, parseDurationMs(""))
    }

    // --- EXDATE ----------------------------------------------------------------

    @Test
    fun `parses a UTC exdate list`() {
        val parsed = parseExDates("20260710T120000Z,20260717T120000Z", null)
        assertEquals(2, parsed.size)
        assertEquals(utc("20260710T120000"), parsed[0])
        assertEquals(utc("20260717T120000"), parsed[1])
    }

    @Test
    fun `honours the TZID prefix over the fallback zone`() {
        val parsed = parseExDates("TZID=America/Sao_Paulo:20260710T090000", "UTC")
        val expected = SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("America/Sao_Paulo")
        }.parse("20260710T090000")!!.time
        assertEquals(listOf(expected), parsed)
    }

    @Test
    fun `empty exdate is not a date`() {
        assertTrue(parseExDates(null, "UTC").isEmpty())
        assertTrue(parseExDates("  ", "UTC").isEmpty())
    }

    // --- series ICS ------------------------------------------------------------

    @Test
    fun `series keeps one UID across master and its override`() {
        val start = utc("20260810T120000")
        val master = draft(uid = "series-uid@m9box", start = start, rrule = "FREQ=WEEKLY")
        val override = draft(uid = "ignored", start = start + WEEK_MS + HOUR_MS)

        val ics = ICalMapper.buildSeriesIcs(
            master = master,
            exceptions = listOf(ExceptionDraft(start + WEEK_MS, override)),
            exDatesMs = listOf(start + 2 * WEEK_MS)
        )

        // Exactly one UID value, shared by both VEVENTs — a second UID would make
        // the server treat the override as an unrelated event.
        val uids = Regex("UID:(.*)").findAll(ics).map { it.groupValues[1].trim() }.toSet()
        assertEquals(setOf("series-uid@m9box"), uids)
        assertEquals(2, Regex("BEGIN:VEVENT").findAll(ics).count())
        assertTrue(ics.contains("RECURRENCE-ID"))
        assertTrue(ics.contains("RRULE:FREQ=WEEKLY"))
        assertTrue(ics.contains("EXDATE"))
    }

    @Test
    fun `plain event serializes without recurrence noise`() {
        val ics = ICalMapper.buildSeriesIcs(draft(uid = null, start = utc("20260810T120000")))
        assertEquals(1, Regex("BEGIN:VEVENT").findAll(ics).count())
        assertFalse(ics.contains("RECURRENCE-ID"))
        assertFalse(ics.contains("EXDATE"))
        assertTrue(ics.contains("SUMMARY:Reunião"))
    }

    // --- vCard -----------------------------------------------------------------

    @Test
    fun `vcard always carries FN even when only a phone is known`() {
        val vcf = VCardBuilder.build(
            LocalContact(
                uid = null, displayName = null, given = null, family = null,
                middle = null, prefix = null, suffix = null,
                phones = listOf(LocalPhone("+5581999990000", AndroidPhoneType.MOBILE))
            )
        )
        assertTrue(vcf.contains("VERSION:3.0"))
        assertTrue(vcf.contains("FN:+5581999990000"))
        assertTrue(vcf.contains("TEL"))
        // ez-vcard emits parameter values verbatim, i.e. TYPE=cell in lower case.
        assertTrue(vcf.contains("cell", ignoreCase = true))
    }

    @Test
    fun `vcard maps structured name and typed fields`() {
        val vcf = VCardBuilder.build(
            LocalContact(
                uid = "abc-123", displayName = "Emílio Fonseca", given = "Emílio",
                family = "Fonseca", middle = null, prefix = null, suffix = null,
                phones = listOf(LocalPhone("+5581988887777", AndroidPhoneType.WORK)),
                emails = listOf(LocalEmail("emilio@teste100.m9network.cloud", AndroidEmailType.WORK)),
                organization = "M9Box", jobTitle = "CTO", note = "cliente"
            )
        )
        assertTrue(vcf.contains("UID:abc-123"))
        assertTrue(vcf.contains("FN:Emílio Fonseca"))
        assertTrue(vcf.contains("N:Fonseca;Emílio"))
        assertTrue(vcf.contains("ORG:M9Box"))
        assertTrue(vcf.contains("TITLE:CTO"))
        assertTrue(vcf.contains("NOTE:cliente"))
        assertTrue(vcf.contains("work", ignoreCase = true))
    }

    // --- merge: nothing the device never saw may be lost -------------------------

    @Test
    fun `merging an event keeps server-only properties`() {
        val existing = """
            BEGIN:VCALENDAR
            VERSION:2.0
            PRODID:-//Nextcloud//EN
            BEGIN:VEVENT
            UID:server-uid@box
            DTSTAMP:20260801T120000Z
            DTSTART:20260810T120000Z
            DTEND:20260810T130000Z
            SUMMARY:Titulo antigo
            STATUS:CONFIRMED
            CATEGORIES:Trabalho,Cliente
            ATTACH:https://box.teste100/s/contrato.pdf
            X-NEXTCLOUD-CUSTOM:mantem
            END:VEVENT
            END:VCALENDAR
        """.trimIndent().replace("\n", "\r\n")

        val merged = ICalMapper.mergeSeriesIntoIcs(
            existing,
            draft(uid = null, start = utc("20260810T140000")).copy(summary = "Titulo novo")
        )

        assertTrue(merged.contains("SUMMARY:Titulo novo"))
        assertFalse(merged.contains("Titulo antigo"))
        assertTrue(merged.contains("UID:server-uid@box"))
        assertTrue(merged.contains("STATUS:CONFIRMED"))
        assertTrue(merged.contains("CATEGORIES:Trabalho,Cliente"))
        assertTrue(merged.contains("contrato.pdf"))
        assertTrue(merged.contains("X-NEXTCLOUD-CUSTOM:mantem"))
    }

    @Test
    fun `merging drops a recurrence the user turned off`() {
        val existing = """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VEVENT
            UID:u@box
            DTSTAMP:20260801T120000Z
            DTSTART:20260810T120000Z
            DTEND:20260810T130000Z
            RRULE:FREQ=DAILY
            SUMMARY:Diario
            END:VEVENT
            END:VCALENDAR
        """.trimIndent().replace("\n", "\r\n")

        val merged = ICalMapper.mergeSeriesIntoIcs(
            existing, draft(uid = null, start = utc("20260810T120000"), rrule = null)
        )
        assertFalse(merged.contains("RRULE"))
    }

    @Test
    fun `merging a contact keeps fields the device never mapped`() {
        val existing = """
            BEGIN:VCARD
            VERSION:3.0
            UID:card-1
            FN:Nome Antigo
            N:Antigo;Nome;;;
            TEL;TYPE=cell:+5581900000000
            BDAY:19900215
            IMPP:xmpp:alguem@jabber.org
            CATEGORIES:Clientes
            X-CUSTOM-FIELD:preservar
            END:VCARD
        """.trimIndent().replace("\n", "\r\n")

        val merged = VCardBuilder.merge(
            existing,
            LocalContact(
                uid = "card-1", displayName = "Nome Novo", given = "Nome", family = "Novo",
                middle = null, prefix = null, suffix = null,
                phones = listOf(LocalPhone("+5581911112222", AndroidPhoneType.MOBILE))
            )
        )

        assertTrue(merged.contains("FN:Nome Novo"))
        assertTrue(merged.contains("+5581911112222"))
        assertFalse(merged.contains("+5581900000000"))
        // ez-vcard normalizes the date shape (19900215 -> 1990-02-15); what matters
        // is that the birthday survived the round trip at all.
        assertTrue(merged.contains("BDAY"))
        assertTrue(merged.contains("1990"))
        assertTrue(merged.contains("IMPP"))
        assertTrue(merged.contains("CATEGORIES:Clientes"))
        assertTrue(merged.contains("X-CUSTOM-FIELD:preservar"))
    }

    @Test
    fun `guests become attendees with the account as organizer`() {
        val ics = ICalMapper.buildSeriesIcs(
            draft(uid = null, start = utc("20260810T120000")).copy(
                attendees = listOf("convidado@teste100.m9network.cloud"),
                organizerEmail = "iuri@teste100.m9network.cloud"
            )
        )
        assertTrue(ics.contains("ATTENDEE"))
        assertTrue(ics.contains("convidado@teste100.m9network.cloud"))
        assertTrue(ics.contains("ORGANIZER:mailto:iuri@teste100.m9network.cloud"))
    }

    @Test
    fun `an event without guests carries no organizer`() {
        val ics = ICalMapper.buildSeriesIcs(
            draft(uid = null, start = utc("20260810T120000")).copy(organizerEmail = "iuri@teste100.m9network.cloud")
        )
        assertFalse(ics.contains("ORGANIZER"))
    }

    @Test
    fun `the organizer older builds wrote is replaced by the user address`() {
        val merged = ICalMapper.mergeSeriesIntoIcs(
            serverEvent(
                "ORGANIZER:mailto:iuri@box.teste100.m9network.cloud",
                "ATTENDEE;PARTSTAT=ACCEPTED:mailto:iuri@box.teste100.m9network.cloud",
                "ATTENDEE;PARTSTAT=NEEDS-ACTION:mailto:convidado@teste100.m9network.cloud"
            ),
            draft(uid = "srv-1", start = utc("20260810T120000")).copy(organizerEmail = "iuri@teste100.m9network.cloud"),
            staleOrganizer = "iuri@box.teste100.m9network.cloud"
        )
        assertTrue(merged.contains("ORGANIZER:mailto:iuri@teste100.m9network.cloud"))
        assertFalse(merged.contains("box.teste100"))
        assertTrue(merged.contains("convidado@teste100.m9network.cloud"))
    }

    @Test
    fun `an invitation from someone else keeps its organizer`() {
        val merged = ICalMapper.mergeSeriesIntoIcs(
            serverEvent(
                "ORGANIZER:mailto:chefe@outra.com.br",
                "ATTENDEE:mailto:iuri@teste100.m9network.cloud"
            ),
            draft(uid = "srv-1", start = utc("20260810T120000")).copy(
                attendees = listOf("novo@teste100.m9network.cloud"),
                organizerEmail = "iuri@teste100.m9network.cloud"
            ),
            staleOrganizer = "iuri@box.teste100.m9network.cloud"
        )
        assertTrue(merged.contains("ORGANIZER:mailto:chefe@outra.com.br"))
        assertFalse(merged.contains("ORGANIZER:mailto:iuri@teste100"))
        // The user's own reply is not on the phone, so it stays as the server has it.
        assertTrue(merged.contains("ATTENDEE:mailto:iuri@teste100.m9network.cloud"))
        assertTrue(merged.contains("novo@teste100.m9network.cloud"))
    }

    @Test
    fun `an edit without guests never makes the user organizer of someone else's list`() {
        val merged = ICalMapper.mergeSeriesIntoIcs(
            serverEvent("ATTENDEE:mailto:alguem@outra.com.br"),
            draft(uid = "srv-1", start = utc("20260810T120000")).copy(organizerEmail = "iuri@teste100.m9network.cloud"),
            staleOrganizer = "iuri@box.teste100.m9network.cloud"
        )
        assertFalse(merged.contains("ORGANIZER"))
        assertTrue(merged.contains("alguem@outra.com.br"))
    }

    @Test
    fun `a new occurrence of someone else's series keeps their organizer`() {
        val start = utc("20260810T120000")
        val merged = ICalMapper.mergeSeriesIntoIcs(
            serverEvent("RRULE:FREQ=DAILY;COUNT=5", "ORGANIZER:mailto:chefe@outra.com.br"),
            draft(uid = "srv-1", start = start, rrule = "FREQ=DAILY;COUNT=5")
                .copy(organizerEmail = "iuri@teste100.m9network.cloud"),
            listOf(
                ExceptionDraft(
                    recurrenceIdMs = start + DAY_MS,
                    draft = draft(uid = "srv-1", start = start + DAY_MS + HOUR_MS).copy(
                        attendees = listOf("novo@teste100.m9network.cloud"),
                        organizerEmail = "iuri@teste100.m9network.cloud"
                    )
                )
            ),
            staleOrganizer = "iuri@box.teste100.m9network.cloud"
        )
        assertFalse(merged.contains("ORGANIZER:mailto:iuri@teste100"))
        assertEquals(2, Regex("ORGANIZER:mailto:chefe@outra.com.br").findAll(merged).count())
    }

    @Test
    fun `a stale organizer on an event without guests is just dropped`() {
        val merged = ICalMapper.mergeSeriesIntoIcs(
            serverEvent("ORGANIZER:mailto:iuri@box.teste100.m9network.cloud"),
            draft(uid = "srv-1", start = utc("20260810T120000")).copy(organizerEmail = "iuri@teste100.m9network.cloud"),
            staleOrganizer = "iuri@box.teste100.m9network.cloud"
        )
        assertFalse(merged.contains("ORGANIZER"))
    }

    @Test
    fun `the user is never uploaded as a guest`() {
        val account = "iuri@box.teste100.m9network.cloud"
        assertTrue(isSelf("IURI@teste100.m9network.cloud", "iuri@teste100.m9network.cloud", account))
        assertTrue(isSelf(account, null, account))
        assertFalse(isSelf("convidado@teste100.m9network.cloud", "iuri@teste100.m9network.cloud", account))
    }

    @Test
    fun `reads the user address from the principal`() {
        val xml = principal(
            "<d:href>/remote.php/dav/principals/users/iuri/</d:href>" +
                "<d:href>mailto:Iuri@teste100.m9network.cloud</d:href>"
        )
        // As the server wrote it: the server compares the ORGANIZER with this set.
        assertEquals("Iuri@teste100.m9network.cloud", MultiStatusParser.parseUserAddress(xml))
    }

    @Test
    fun `an account without e-mail has no address`() {
        val xml = principal("<d:href>/remote.php/dav/principals/users/iuri/</d:href>")
        assertNull(MultiStatusParser.parseUserAddress(xml))
    }

    // --- helpers ---------------------------------------------------------------

    private fun principal(hrefs: String) = """<?xml version="1.0"?>
<d:multistatus xmlns:d="DAV:" xmlns:cal="urn:ietf:params:xml:ns:caldav"><d:response>
<d:href>/remote.php/dav/principals/users/iuri/</d:href>
<d:propstat><d:prop><cal:calendar-user-address-set>$hrefs</cal:calendar-user-address-set></d:prop>
<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>"""

    private fun serverEvent(vararg lines: String) = (
        listOf(
            "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Nextcloud//EN", "BEGIN:VEVENT", "UID:srv-1",
            "DTSTAMP:20260801T000000Z", "DTSTART:20260810T120000Z", "DTEND:20260810T130000Z", "SUMMARY:Antes"
        ) + lines + listOf("END:VEVENT", "END:VCALENDAR")
        ).joinToString("\r\n", postfix = "\r\n")

    private fun draft(uid: String?, start: Long, rrule: String? = null) = EventDraft(
        uid = uid,
        calendarHref = "/remote.php/dav/calendars/iuri/personal/",
        resourceHref = null,
        etag = null,
        summary = "Reunião",
        location = null,
        description = null,
        start = start,
        end = start + HOUR_MS,
        allDay = false,
        timeZoneId = "UTC",
        rrule = rrule,
        reminders = listOf(Reminder(15)),
        attendees = emptyList()
    )

    private fun utc(stamp: String): Long =
        SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .parse(stamp)!!.time

    private companion object {
        const val HOUR_MS = 60 * 60 * 1000L
        const val WEEK_MS = 7 * 24 * 60 * 60 * 1000L
        const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
