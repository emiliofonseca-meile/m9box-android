/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * ContactsContract rows <-> vCard, both ways in one place so they cannot drift
 * apart, and free of Android types so it can be unit-tested on the JVM.
 * New cards are vCard 3.0 on purpose: it is what Nextcloud Contacts writes by
 * default and what every CardDAV consumer in the fleet already reads.
 */
package com.nextcloud.m9box.sync.upload

import ezvcard.Ezvcard
import ezvcard.VCard
import ezvcard.VCardVersion
import ezvcard.parameter.AddressType
import ezvcard.parameter.EmailType
import ezvcard.parameter.ImageType
import ezvcard.parameter.TelephoneType
import ezvcard.property.Address
import ezvcard.property.Email
import ezvcard.property.FormattedName
import ezvcard.property.Nickname
import ezvcard.property.Note
import ezvcard.property.Organization
import ezvcard.property.Photo
import ezvcard.property.StructuredName
import ezvcard.property.Telephone
import ezvcard.property.Title
import ezvcard.property.Uid
import ezvcard.property.Url
import ezvcard.property.VCardProperty
import java.util.UUID

/** Android phone type constants, mirrored so this file stays Android-free. */
object AndroidPhoneType {
    const val HOME = 1
    const val MOBILE = 2
    const val WORK = 3
    const val FAX_WORK = 4
    const val FAX_HOME = 5
    const val PAGER = 6
    const val OTHER = 7
}

/** Android email type constants. */
object AndroidEmailType {
    const val HOME = 1
    const val WORK = 2
    const val OTHER = 3
}

/** Android postal address type constants. */
object AndroidPostalType {
    const val HOME = 1
    const val WORK = 2
    const val OTHER = 3
}

data class LocalPhone(val number: String, val androidType: Int)
data class LocalEmail(val address: String, val androidType: Int)
data class LocalPostal(
    val street: String?,
    val city: String?,
    val region: String?,
    val postcode: String?,
    val country: String?,
    val poBox: String? = null,
    val neighborhood: String? = null,
    val androidType: Int = AndroidPostalType.OTHER
)

/** A contact with exactly the fields that live in ContactsContract. */
data class LocalContact(
    val uid: String?,
    val displayName: String?,
    val given: String?,
    val family: String?,
    val middle: String?,
    val prefix: String?,
    val suffix: String?,
    val phones: List<LocalPhone> = emptyList(),
    val emails: List<LocalEmail> = emptyList(),
    val organization: String? = null,
    val jobTitle: String? = null,
    val postals: List<LocalPostal> = emptyList(),
    val note: String? = null,
    val nickname: String? = null,
    val urls: List<String> = emptyList(),
    val photo: ByteArray? = null,
    /** False = the photo is still the one that came from the server, so leave the server's alone. */
    val photoChanged: Boolean = photo != null,
    val phoneticGiven: String? = null,
    val phoneticMiddle: String? = null,
    val phoneticFamily: String? = null,
    val department: String? = null
)

object VCardBuilder {

    // What other CardDAV clients use; vCard itself has no phonetic name.
    private const val PHONETIC_GIVEN = "X-PHONETIC-FIRST-NAME"
    private const val PHONETIC_MIDDLE = "X-PHONETIC-MIDDLE-NAME"
    private const val PHONETIC_FAMILY = "X-PHONETIC-LAST-NAME"

    /** The part of a server card that the phone shows. */
    fun read(vcard: VCard): LocalContact {
        val name = vcard.structuredName
        val company = vcard.organization?.values.orEmpty()
        return LocalContact(
            uid = vcard.uid?.value,
            displayName = vcard.formattedName?.value.orNull(),
            given = name?.given.orNull(),
            family = name?.family.orNull(),
            middle = name?.additionalNames?.joinToString(" ").orNull(),
            prefix = name?.prefixes?.joinToString(" ").orNull(),
            suffix = name?.suffixes?.joinToString(" ").orNull(),
            phones = vcard.telephoneNumbers.mapNotNull { tel ->
                number(tel)?.let { LocalPhone(it, androidPhoneType(tel.types)) }
            },
            emails = vcard.emails.mapNotNull { email ->
                email.value.orNull()?.let { LocalEmail(it, androidEmailType(email.types)) }
            },
            organization = company.getOrNull(0).orNull(),
            department = company.getOrNull(1).orNull(),
            jobTitle = vcard.titles.firstOrNull()?.value.orNull(),
            postals = vcard.addresses.map(::postal).filterNot(::isEmpty),
            note = vcard.notes.firstOrNull()?.value.orNull(),
            nickname = vcard.nickname?.values?.firstOrNull().orNull(),
            urls = vcard.urls.mapNotNull { it.value.orNull() },
            photo = vcard.photos.firstOrNull()?.data?.takeIf { it.isNotEmpty() },
            phoneticGiven = vcard.getExtendedProperty(PHONETIC_GIVEN)?.value.orNull(),
            phoneticMiddle = vcard.getExtendedProperty(PHONETIC_MIDDLE)?.value.orNull(),
            phoneticFamily = vcard.getExtendedProperty(PHONETIC_FAMILY)?.value.orNull()
        )
    }

    /**
     * Merge the device's view INTO the card already on the server. The Contacts
     * provider only holds the fields the pull mapped, so rebuilding from scratch
     * would drop BDAY, IMPP, CATEGORIES, X-* and anything else the Box carries.
     * Falls back to a fresh card if the stored one cannot be parsed.
     *
     * [fromOlderVersion]: the phone's row was written by an app version that did not know departments, phonetic
     * names nor address types. Their absence is not the user's doing, so it must not erase them on the server.
     */
    fun merge(existingVcf: String, contact: LocalContact, fromOlderVersion: Boolean = false): String {
        val vcard = runCatching { Ezvcard.parse(existingVcf).first() }.getOrNull()
            ?: return build(contact)
        val complete = if (fromOlderVersion) fillGaps(contact, read(vcard)) else contact
        applyDeviceOwnedFields(vcard, complete)
        // Same version it had: writing a 4.0 card as 3.0 drops what only 4.0 knows (GENDER, RELATED...).
        val version = vcard.version?.takeIf { it != VCardVersion.V2_1 } ?: VCardVersion.V3_0
        return Ezvcard.write(vcard).version(version).prodId(false).go()
    }

    fun build(contact: LocalContact): String {
        val vcard = VCard()
        vcard.uid = Uid(contact.uid ?: "urn:uuid:${UUID.randomUUID()}")

        val hasStructured = listOfNotNull(
            contact.given, contact.family, contact.middle, contact.prefix, contact.suffix
        ).any { it.isNotBlank() }
        if (hasStructured) {
            vcard.structuredName = StructuredName().apply {
                given = contact.given?.takeIf { it.isNotBlank() }
                family = contact.family?.takeIf { it.isNotBlank() }
                contact.middle?.takeIf { it.isNotBlank() }?.let { additionalNames.add(it) }
                contact.prefix?.takeIf { it.isNotBlank() }?.let { prefixes.add(it) }
                contact.suffix?.takeIf { it.isNotBlank() }?.let { suffixes.add(it) }
            }
        }

        // FN is mandatory in vCard 3.0; Sabre rejects cards without it.
        val formatted = contact.displayName?.takeIf { it.isNotBlank() }
            ?: listOfNotNull(contact.given, contact.family).joinToString(" ").trim().takeIf { it.isNotEmpty() }
            ?: contact.organization.orNull()
            ?: contact.emails.firstOrNull()?.address
            ?: contact.phones.firstOrNull()?.number
            ?: "?"
        vcard.formattedName = FormattedName(formatted)
        setPhoneticName(vcard, contact)

        for (phone in contact.phones) {
            if (phone.number.isBlank()) continue
            vcard.telephoneNumbers.add(
                Telephone(phone.number).apply { types.addAll(telephoneTypes(phone.androidType)) }
            )
        }
        for (email in contact.emails) {
            if (email.address.isBlank()) continue
            vcard.emails.add(Email(email.address).apply { types.add(emailType(email.androidType)) })
        }

        vcard.organization = organization(listOf(contact.organization.orEmpty(), contact.department.orEmpty()))
        if (!contact.jobTitle.isNullOrBlank()) vcard.titles.add(Title(contact.jobTitle))

        for (postal in contact.postals) {
            if (isEmpty(postal)) continue
            vcard.addresses.add(
                Address().apply {
                    streetAddress = postal.street
                    locality = postal.city
                    region = postal.region
                    postalCode = postal.postcode
                    country = postal.country
                    poBox = postal.poBox
                    extendedAddress = postal.neighborhood
                    addressType(postal.androidType)?.let { types.add(it) }
                }
            )
        }

        contact.note?.takeIf { it.isNotBlank() }?.let { vcard.notes.add(Note(it)) }
        contact.nickname?.takeIf { it.isNotBlank() }?.let {
            vcard.nickname = Nickname().apply { values.add(it) }
        }
        for (url in contact.urls) {
            if (url.isNotBlank()) vcard.urls.add(Url(url))
        }
        contact.photo?.takeIf { it.isNotEmpty() }?.let {
            vcard.photos.add(Photo(it, if (it[0] == PNG_FIRST_BYTE) ImageType.PNG else ImageType.JPEG))
        }

        return Ezvcard.write(vcard).version(VCardVersion.V3_0).prodId(false).go()
    }

    private fun fillGaps(contact: LocalContact, server: LocalContact) = contact.copy(
        phoneticGiven = contact.phoneticGiven ?: server.phoneticGiven,
        phoneticMiddle = contact.phoneticMiddle ?: server.phoneticMiddle,
        phoneticFamily = contact.phoneticFamily ?: server.phoneticFamily,
        department = contact.department ?: server.department,
        phones = contact.phones.map { mine -> server.phones.firstOrNull { it.number == mine.number } ?: mine },
        postals = contact.postals.map { mine ->
            server.postals.firstOrNull {
                it.street.orEmpty().startsWith(mine.street.orEmpty()) &&
                    it.copy(street = mine.street, poBox = null, neighborhood = null, androidType = mine.androidType) == mine
            } ?: mine
        }
    )

    /**
     * Overwrite only what the user changed on the phone. The phone shows a simplified card (one note, a handful of
     * phone types, no labels), so writing back a field nobody touched would flatten the server's version of it.
     */
    private fun applyDeviceOwnedFields(vcard: VCard, contact: LocalContact) {
        val rebuilt = runCatching { Ezvcard.parse(build(contact)).first() }.getOrNull() ?: return
        val shown = read(vcard)

        if (shown.displayName != contact.displayName.orNull()) vcard.formattedName = rebuilt.formattedName
        // A card with only a display name: Android splits it by itself, and a guess is not worth writing back.
        val guessed = shown.nameParts().all { it == null } && shown.displayName == contact.displayName.orNull()
        if (shown.nameParts() != contact.nameParts() && !guessed) vcard.structuredName = rebuilt.structuredName
        setPhoneticName(vcard, contact)
        if (shown.organization != contact.organization.orNull() || shown.department != contact.department.orNull()) {
            val unseen = vcard.organization?.values.orEmpty().drop(2)
            val company = listOf(contact.organization.orEmpty(), contact.department.orEmpty()) + unseen
            vcard.organization = organization(company)
        }
        if (shown.nickname != contact.nickname.orNull()) vcard.nickname = rebuilt.nickname
        if (shown.jobTitle != contact.jobTitle.orNull()) replaceFirst(vcard.titles, rebuilt.titles)
        if (shown.note != contact.note.orNull()) replaceFirst(vcard.notes, rebuilt.notes)

        replaceChanged(vcard.telephoneNumbers, rebuilt.telephoneNumbers) { number(it) to androidPhoneType(it.types) }
        replaceChanged(vcard.emails, rebuilt.emails) { it.value to androidEmailType(it.types) }
        replaceChanged(vcard.addresses, rebuilt.addresses, ::postal)
        replaceChanged(vcard.urls, rebuilt.urls) { it.value }

        if (contact.photoChanged) {
            vcard.photos.clear()
            vcard.photos.addAll(rebuilt.photos)
        }
    }

    /** The phone's list wins; an entry it shows just like the server's keeps the server's property, label and all. */
    private fun <P : VCardProperty> replaceChanged(server: MutableList<P>, device: List<P>, shownAs: (P) -> Any?) {
        val untouched = server.toMutableList()
        val result = device.map { mine ->
            val index = untouched.indexOfFirst { shownAs(it) == shownAs(mine) }
            if (index >= 0) untouched.removeAt(index) else mine
        }
        server.clear()
        server.addAll(result)
    }

    /** The phone only shows the first one; the others are not its to delete. */
    private fun <P : VCardProperty> replaceFirst(server: MutableList<P>, device: List<P>) {
        val others = server.drop(1)
        server.clear()
        server.addAll(device + others)
    }

    private fun organization(units: List<String>): Organization? =
        units.dropLastWhile { it.isBlank() }.takeIf { it.isNotEmpty() }?.let { Organization().apply { values.addAll(it) } }

    private fun setPhoneticName(vcard: VCard, contact: LocalContact) {
        for ((property, value) in listOf(
            PHONETIC_GIVEN to contact.phoneticGiven,
            PHONETIC_MIDDLE to contact.phoneticMiddle,
            PHONETIC_FAMILY to contact.phoneticFamily
        )) {
            if (value.isNullOrBlank()) vcard.removeExtendedProperty(property) else vcard.setExtendedProperty(property, value)
        }
    }

    private fun LocalContact.nameParts() = listOf(given, family, middle, prefix, suffix).map { it.orNull() }

    private fun postal(address: Address) = LocalPostal(
        // "Full": a comma the writer did not escape ("Rua A, 10") splits the value, and the plain getter drops the rest.
        street = address.streetAddressFull.orNull(),
        city = address.locality.orNull(),
        region = address.region.orNull(),
        postcode = address.postalCode.orNull(),
        country = address.country.orNull(),
        poBox = address.poBox.orNull(),
        neighborhood = address.extendedAddressFull.orNull(),
        androidType = when {
            address.types.contains(AddressType.HOME) -> AndroidPostalType.HOME
            address.types.contains(AddressType.WORK) -> AndroidPostalType.WORK
            else -> AndroidPostalType.OTHER
        }
    )

    private fun isEmpty(postal: LocalPostal) = with(postal) {
        listOf(street, city, region, postcode, country, poBox, neighborhood).all { it.isNullOrBlank() }
    }

    /** vCard 4 writes phones as tel: links. */
    private fun number(tel: Telephone): String? = (tel.text ?: tel.uri?.number).orNull()

    private fun telephoneTypes(androidType: Int): List<TelephoneType> = when (androidType) {
        AndroidPhoneType.MOBILE -> listOf(TelephoneType.CELL)
        AndroidPhoneType.HOME -> listOf(TelephoneType.HOME)
        AndroidPhoneType.WORK -> listOf(TelephoneType.WORK)
        AndroidPhoneType.FAX_WORK -> listOf(TelephoneType.WORK, TelephoneType.FAX)
        AndroidPhoneType.FAX_HOME -> listOf(TelephoneType.HOME, TelephoneType.FAX)
        AndroidPhoneType.PAGER -> listOf(TelephoneType.PAGER)
        else -> listOf(TelephoneType.VOICE)
    }

    private fun androidPhoneType(types: List<TelephoneType>): Int = when {
        types.contains(TelephoneType.FAX) ->
            if (types.contains(TelephoneType.HOME)) AndroidPhoneType.FAX_HOME else AndroidPhoneType.FAX_WORK

        types.contains(TelephoneType.PAGER) -> AndroidPhoneType.PAGER
        types.contains(TelephoneType.CELL) -> AndroidPhoneType.MOBILE
        types.contains(TelephoneType.HOME) -> AndroidPhoneType.HOME
        types.contains(TelephoneType.WORK) -> AndroidPhoneType.WORK
        else -> AndroidPhoneType.OTHER
    }

    private fun emailType(androidType: Int): EmailType = when (androidType) {
        AndroidEmailType.HOME -> EmailType.HOME
        AndroidEmailType.WORK -> EmailType.WORK
        else -> EmailType.INTERNET
    }

    private fun androidEmailType(types: List<EmailType>): Int = when {
        types.contains(EmailType.HOME) -> AndroidEmailType.HOME
        types.contains(EmailType.WORK) -> AndroidEmailType.WORK
        else -> AndroidEmailType.OTHER
    }

    private fun addressType(androidType: Int): AddressType? = when (androidType) {
        AndroidPostalType.HOME -> AddressType.HOME
        AndroidPostalType.WORK -> AddressType.WORK
        else -> null
    }

    private fun String?.orNull(): String? = this?.takeIf { it.isNotBlank() }

    private const val PNG_FIRST_BYTE = 0x89.toByte()
}
