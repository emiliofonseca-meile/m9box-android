/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * "Save to: M9 Box" in the phone's Contacts app. Covers what decides whether the account is offered at all
 * (the contacts schema), whether every field it offers survives the trip to the Box and back, and which address
 * book a new contact goes to.
 */
package com.nextcloud.m9box.sync

import com.nextcloud.m9box.sync.carddav.AddressBookCollection
import com.nextcloud.m9box.sync.carddav.CardDavClient
import com.nextcloud.m9box.sync.carddav.personalBook
import com.nextcloud.m9box.sync.upload.AndroidEmailType
import com.nextcloud.m9box.sync.upload.AndroidPhoneType
import com.nextcloud.m9box.sync.upload.AndroidPostalType
import com.nextcloud.m9box.sync.upload.LocalContact
import com.nextcloud.m9box.sync.upload.LocalEmail
import com.nextcloud.m9box.sync.upload.LocalPhone
import com.nextcloud.m9box.sync.upload.LocalPostal
import com.nextcloud.m9box.sync.upload.VCardBuilder
import ezvcard.Ezvcard
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ContactsMappingTest {

    // --- schema: one missing attribute and the Contacts app drops the whole account ---------------------------------

    @Test
    fun `schema has everything the Contacts app demands`() {
        val name = kind("name")
        for (attribute in listOf(
            "supportsPrefix",
            "supportsMiddleName",
            "supportsSuffix",
            "supportsPhoneticFamilyName",
            "supportsPhoneticMiddleName",
            "supportsPhoneticGivenName"
        )) {
            assertEquals(attribute, "true", name.getAttribute(attribute))
        }
        kind("photo")
    }

    @Test
    fun `every type the schema offers comes back from the server as the same type`() {
        val phones = mapOf(
            "home" to AndroidPhoneType.HOME,
            "mobile" to AndroidPhoneType.MOBILE,
            "work" to AndroidPhoneType.WORK,
            "fax_work" to AndroidPhoneType.FAX_WORK,
            "fax_home" to AndroidPhoneType.FAX_HOME,
            "pager" to AndroidPhoneType.PAGER,
            "other" to AndroidPhoneType.OTHER
        )
        val emails = mapOf(
            "home" to AndroidEmailType.HOME,
            "work" to AndroidEmailType.WORK,
            "other" to AndroidEmailType.OTHER
        )
        val postals = mapOf(
            "home" to AndroidPostalType.HOME,
            "work" to AndroidPostalType.WORK,
            "other" to AndroidPostalType.OTHER
        )

        for (type in types("phone")) {
            val phone = LocalPhone("+5581999990000", phones.getValue(type))
            assertEquals(type, listOf(phone), roundTrip(contact().copy(phones = listOf(phone))).phones)
        }
        for (type in types("email")) {
            val email = LocalEmail("a@cliente.example", emails.getValue(type))
            assertEquals(type, listOf(email), roundTrip(contact().copy(emails = listOf(email))).emails)
        }
        for (type in types("postal")) {
            val postal = postal().copy(androidType = postals.getValue(type))
            assertEquals(type, listOf(postal), roundTrip(contact().copy(postals = listOf(postal))).postals)
        }
    }

    @Test
    fun `a full contact survives the round trip`() {
        val full = contact().copy(
            uid = "card-1",
            middle = "Clara",
            prefix = "Dra.",
            suffix = "Jr.",
            phoneticGiven = "Maria",
            phoneticMiddle = "Klara",
            phoneticFamily = "Suza",
            phones = listOf(LocalPhone("+5581999990000", AndroidPhoneType.MOBILE)),
            emails = listOf(LocalEmail("maria@cliente.example", AndroidEmailType.WORK)),
            organization = "Padaria",
            department = "Compras",
            jobTitle = "Gerente",
            postals = listOf(postal()),
            note = "linha 1\nlinha 2; com, pontuação",
            nickname = "Mari",
            urls = listOf("https://cliente.example")
        )
        assertEquals(full, roundTrip(full))
    }

    @Test
    fun `a contact with only a company is named after it`() {
        val vcf = VCardBuilder.build(
            contact().copy(displayName = null, given = null, family = null, organization = "Padaria")
        )
        assertTrue(vcf, vcf.contains("FN:Padaria"))
    }

    // --- editing: what the user did not touch stays as it is on the server ------------------------------------------

    @Test
    fun `editing one field leaves the others exactly as the server has them`() {
        val onServer = card(
            "FN:Maria Souza",
            "N:Souza;Maria;Clara,Luiza;;",
            "TEL;TYPE=WORK,CELL,PREF:+5581911110000",
            "item1.TEL;TYPE=CAR:+5581922220000",
            "item1.X-ABLABEL:Carro da firma",
            "EMAIL;TYPE=HOME,PREF:maria@cliente.example",
            "ORG:Padaria;Compras;Turno da noite",
            "NOTE:primeira",
            "NOTE:segunda"
        )
        val edited = onDevice(onServer).let {
            it.copy(phones = it.phones + LocalPhone("+5581933330000", AndroidPhoneType.HOME), note = "mudou")
        }

        val merged = Ezvcard.parse(VCardBuilder.merge(onServer, edited)).first()

        assertEquals(
            listOf("+5581911110000", "+5581922220000", "+5581933330000"),
            merged.telephoneNumbers.map { it.text }
        )
        assertEquals(setOf("work", "cell", "pref"), merged.telephoneNumbers[0].types.map { it.value.lowercase() }.toSet())
        assertEquals("item1", merged.telephoneNumbers[1].group)
        assertEquals("Carro da firma", merged.getExtendedProperty("X-ABLABEL").value)
        assertEquals(setOf("home", "pref"), merged.emails[0].types.map { it.value.lowercase() }.toSet())
        assertEquals(listOf("Clara", "Luiza"), merged.structuredName.additionalNames)
        assertEquals(listOf("Padaria", "Compras", "Turno da noite"), merged.organization.values)
        assertEquals(listOf("mudou", "segunda"), merged.notes.map { it.value })
    }

    @Test
    fun `changing the company keeps the units the phone does not show`() {
        val onServer = card("FN:Maria", "ORG:Padaria;Compras;Turno da noite")
        val merged = VCardBuilder.merge(onServer, onDevice(onServer).copy(organization = "Mercado"))
        assertEquals(
            listOf("Mercado", "Compras", "Turno da noite"),
            Ezvcard.parse(merged).first().organization.values
        )
    }

    @Test
    fun `a card without structured name does not get one guessed by the phone`() {
        // Android splits a lone display name into given and family by itself.
        val onServer = card("FN:Padaria do Joao", "TEL:+5581911110000")
        val fromPhone = onDevice(onServer).copy(given = "Padaria do", family = "Joao", note = "nova")
        assertNull(Ezvcard.parse(VCardBuilder.merge(onServer, fromPhone)).first().structuredName?.family)

        val renamed = VCardBuilder.merge(onServer, fromPhone.copy(displayName = "Ana Lima", given = "Ana", family = "Lima"))
        assertEquals("Lima", Ezvcard.parse(renamed).first().structuredName.family)
    }

    @Test
    fun `an edit made right after the app update keeps what the old version never showed`() {
        val onServer = card(
            "FN:Maria Souza",
            "N:Souza;Maria;;;",
            "X-PHONETIC-FIRST-NAME:Maria",
            "ORG:Padaria;Compras",
            "TEL;TYPE=HOME,FAX:+5581911110000",
            "ADR;TYPE=HOME:123;Boa Vista;Rua A, 10;Recife;PE;50000-000;Brasil"
        )
        // What version 1.0.13 and older stored on the phone, plus the user's new note.
        val fromPhone = contact().copy(
            organization = "Padaria",
            phones = listOf(LocalPhone("+5581911110000", AndroidPhoneType.HOME)),
            postals = listOf(
                postal().copy(street = "Rua A", poBox = null, neighborhood = null, androidType = AndroidPostalType.OTHER)
            ),
            note = "nova"
        )

        val after = onDevice(VCardBuilder.merge(onServer, fromPhone, fromOlderVersion = true))

        assertEquals(onDevice(onServer).copy(note = "nova"), after)
        assertEquals("Rua A,10", after.postals.single().street?.replace(", ", ","))
    }

    @Test
    fun `fields the user emptied are removed from the server`() {
        val onServer = card("FN:Maria Souza", "N:Souza;Maria;;;", "TEL:+5581911110000", "NOTE:apagar", "TITLE:apagar")
        val merged = VCardBuilder.merge(
            onServer,
            onDevice(onServer).copy(phones = emptyList(), note = null, jobTitle = null)
        )
        assertFalse(merged, merged.contains("TEL"))
        assertFalse(merged, merged.contains("apagar"))
    }

    @Test
    fun `a vCard 4 card stays vCard 4 so nothing exclusive to it is dropped`() {
        val onServer = card("FN:Maria", "GENDER:F", "TEL;VALUE=uri:tel:+5581911110000", version = "4.0")
        val shown = onDevice(onServer)
        assertEquals("+5581911110000", shown.phones.single().number)
        val merged = VCardBuilder.merge(onServer, shown.copy(note = "nova"))
        assertTrue(merged, merged.contains("VERSION:4.0"))
        assertTrue(merged, merged.contains("GENDER:F"))
        assertTrue(merged, merged.contains("+5581911110000"))
    }

    @Test
    fun `the server photo only changes when the user changed it`() {
        val original = byteArrayOf(1, 2, 3, 4)
        val thumbnail = byteArrayOf(9)
        val onServer = VCardBuilder.build(contact().copy(photo = original))
        fun photoAfter(edited: LocalContact) =
            Ezvcard.parse(VCardBuilder.merge(onServer, edited)).first().photos.firstOrNull()?.data

        assertArrayEquals(original, photoAfter(contact().copy(photo = thumbnail, photoChanged = false)))
        assertArrayEquals(thumbnail, photoAfter(contact().copy(photo = thumbnail, photoChanged = true)))
        assertNull(photoAfter(contact().copy(photo = null, photoChanged = true)))
    }

    // --- address books ----------------------------------------------------------------------------------------------

    @Test
    fun `write access comes from the server, not from the book name`() {
        val client = CardDavClient(OkHttpClient(), "https://box.cliente.example", "", "ana")
        val books = client.parseAddressBooks(
            multistatus(
                response("/dav/addressbooks/users/ana/", privileges = listOf("read", "write"), book = false),
                response("/dav/addressbooks/users/ana/contacts/", privileges = listOf("read", "write")),
                response("/dav/addressbooks/users/ana/z-server-generated--system/", privileges = listOf("read"))
            )
        )
        assertEquals(listOf(true, false), books.map { it.canWrite })
    }

    @Test
    fun `a new contact goes to the user's own book and never to a shared one`() {
        val shared = book("equipe_shared_by_bia")
        val system = book("z-server-generated--system", canWrite = false)
        val other = book("fornecedores")
        val contacts = book("contacts")

        assertEquals(contacts, personalBook(listOf(shared, other, system, contacts)))
        assertEquals(other, personalBook(listOf(shared, system, other)))
        assertNull(personalBook(listOf(shared, system)))
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    private fun contact() = LocalContact(
        uid = null,
        displayName = "Maria Souza",
        given = "Maria",
        family = "Souza",
        middle = null,
        prefix = null,
        suffix = null
    )

    private fun postal() = LocalPostal(
        street = "Rua A, 10",
        city = "Recife",
        region = "PE",
        postcode = "50000-000",
        country = "Brasil",
        poBox = "123",
        neighborhood = "Boa Vista",
        androidType = AndroidPostalType.HOME
    )

    private fun onDevice(vcf: String) = VCardBuilder.read(Ezvcard.parse(vcf).first())

    private fun roundTrip(contact: LocalContact) =
        onDevice(VCardBuilder.build(contact)).let { if (contact.uid == null) it.copy(uid = null) else it }

    private fun card(vararg lines: String, version: String = "3.0") =
        (listOf("BEGIN:VCARD", "VERSION:$version", "UID:card-1") + lines + "END:VCARD").joinToString("\r\n")

    private fun book(name: String, canWrite: Boolean = true) =
        AddressBookCollection("/dav/addressbooks/users/ana/$name/", name, null, canWrite)

    private fun multistatus(vararg responses: String) =
        """<d:multistatus xmlns:d="DAV:" xmlns:card="urn:ietf:params:xml:ns:carddav">${responses.joinToString("")}</d:multistatus>"""

    private fun response(href: String, privileges: List<String>, book: Boolean = true) =
        "<d:response><d:href>$href</d:href><d:propstat><d:prop><d:resourcetype><d:collection/>" +
            (if (book) "<card:addressbook/>" else "") +
            "</d:resourcetype><d:current-user-privilege-set>" +
            privileges.joinToString("") { "<d:privilege><d:$it/></d:privilege>" } +
            "</d:current-user-privilege-set></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"

    private val schema by lazy {
        DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/xml/m9box_sync_contacts_structure.xml"))
    }

    private fun kind(name: String): Element {
        val kinds = schema.getElementsByTagName("DataKind")
        return (0 until kinds.length).map { kinds.item(it) as Element }.single { it.getAttribute("kind") == name }
    }

    private fun types(kind: String): List<String> {
        val types = kind(kind).getElementsByTagName("Type")
        return (0 until types.length).map { (types.item(it) as Element).getAttribute("type") }
            .also { assertTrue(it.isNotEmpty()) }
    }
}
