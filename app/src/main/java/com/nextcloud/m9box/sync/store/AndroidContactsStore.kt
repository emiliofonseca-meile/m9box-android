/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Writes CardDAV vCards into the device Contacts provider (ContactsContract) so
 * they appear in the phone's native Contacts app and dialer. One RawContact per
 * vCard, keyed by SOURCE_ID = resource href, ETag in SYNC1. Parsed with ez-vcard.
 *
 * Scope: server -> device. The opposite direction lives in ContactsUploader; the
 * field mapping for both is VCardBuilder. What is not mapped (BDAY, IMPP,
 * categories, X-* extensions) does not show on the phone but stays on the server.
 */
package com.nextcloud.m9box.sync.store

import android.accounts.Account
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Nickname
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Photo
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.CommonDataKinds.Website
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import android.util.Log
import com.nextcloud.m9box.sync.carddav.RemoteVCard
import com.nextcloud.m9box.sync.upload.LocalContact
import com.nextcloud.m9box.sync.upload.VCardBuilder
import com.nextcloud.m9box.sync.upload.photoFingerprint
import ezvcard.Ezvcard

class AndroidContactsStore(private val context: Context, private val account: Account) {

    private val resolver = context.contentResolver

    private class LocalRow(
        val id: Long,
        val href: String?,
        val uploadName: String?,
        val etag: String?,
        val pending: Boolean,
        val photoMark: String?,
        val readOnly: Boolean
    ) {
        /** photoMark is null on rows written by older app versions: those are refreshed once. */
        fun isCurrent(card: RemoteVCard) =
            etag != null && etag == card.etag && photoMark != null && readOnly == card.readOnly
    }

    /**
     * Reconcile the account's contacts with [contacts]. Rows with a pending local change are left alone (the next
     * push decides), and unchanged ones are not rewritten, so the contact on screen keeps its place and its star.
     */
    fun sync(contacts: List<RemoteVCard>) {
        val rows = localRows()
        val (known, new) = rows.partition { it.href != null }
        val local = known.associateBy { it.href }
        // Uploaded, but the answer never came: the row on the phone is this very card, do not add it again.
        val unconfirmed = new.mapNotNullTo(HashSet()) { it.uploadName }

        val onServer = contacts.mapTo(HashSet()) { it.href }
        for (row in known) {
            if (row.href !in onServer && !row.pending) deleteUnlessTouched(row.id)
        }
        for (card in contacts) {
            val row = local[card.href]
            if (row == null && card.href.substringAfterLast('/').removeSuffix(".vcf") in unconfirmed) continue
            if (row == null || (!row.pending && !row.isCurrent(card))) write(card, row?.id)
        }
    }

    /** On the collection, not on the contact's own URI: there the provider ignores the selection. */
    private fun deleteUnlessTouched(id: Long) {
        resolver.delete(
            RawContacts.CONTENT_URI.asSyncAdapter(),
            "${RawContacts._ID}=? AND $NOT_PENDING",
            arrayOf(id.toString())
        )
    }

    private fun localRows(): List<LocalRow> {
        val rows = ArrayList<LocalRow>()
        resolver.query(
            RawContacts.CONTENT_URI.asSyncAdapter(),
            arrayOf(
                RawContacts._ID,
                RawContacts.SOURCE_ID,
                RawContacts.SYNC1,
                RawContacts.DIRTY,
                RawContacts.DELETED,
                PHOTO_MARK,
                READ_ONLY,
                UPLOAD_NAME
            ),
            "${RawContacts.ACCOUNT_NAME}=? AND ${RawContacts.ACCOUNT_TYPE}=?",
            arrayOf(account.name, account.type),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                rows += LocalRow(
                    id = cursor.getLong(0),
                    href = cursor.getString(1),
                    etag = cursor.getString(2),
                    pending = cursor.getInt(3) == 1 || cursor.getInt(4) == 1,
                    photoMark = cursor.getString(5),
                    readOnly = cursor.getInt(6) == 1,
                    uploadName = cursor.getString(7)
                )
            }
        }
        return rows
    }

    private fun write(card: RemoteVCard, id: Long?) {
        val contact = runCatching { VCardBuilder.read(Ezvcard.parse(card.vcard).first()) }.getOrNull() ?: return
        val written = apply(card, contact, id)
            // A photo too big for one transaction must not cost the whole contact.
            ?: contact.photo?.let { apply(card, contact.copy(photo = null), id) }
            ?: return
        val mark = ContentValues().apply { put(PHOTO_MARK, photoFingerprint(thumbnail(written))) }
        resolver.update(rawContactUri(written), mark, null, null)
    }

    /** Insert the contact, or rewrite [id] in place, all or nothing. Null = nothing was written. */
    private fun apply(card: RemoteVCard, contact: LocalContact, id: Long?): Long? {
        val ops = ArrayList<ContentProviderOperation>()
        val header = if (id == null) {
            ContentProviderOperation.newInsert(RawContacts.CONTENT_URI.asSyncAdapter())
                .withValue(RawContacts.ACCOUNT_NAME, account.name)
                .withValue(RawContacts.ACCOUNT_TYPE, account.type)
                .withValue(RawContacts.SOURCE_ID, card.href)
        } else {
            // Fails the batch if the user touched the contact after localRows(): their change goes up first.
            ContentProviderOperation.newUpdate(rawContactUri(id)).withSelection(NOT_PENDING, null).withExpectedCount(1)
        }
        ops.add(
            header
                .withValue(RawContacts.SYNC1, card.etag)
                .withValue(READ_ONLY, card.readOnly.toInt())
                .withValue(RawContacts.RAW_CONTACT_IS_READ_ONLY, card.readOnly.toInt())
                .withValue(RawContacts.DIRTY, 0)
                .build()
        )
        if (id != null) {
            ops.add(
                ContentProviderOperation.newDelete(Data.CONTENT_URI.asSyncAdapter())
                    .withSelection("${Data.RAW_CONTACT_ID}=?", arrayOf(id.toString())).build()
            )
        }
        for ((mimeType, values) in dataRows(contact)) {
            val insert = ContentProviderOperation.newInsert(Data.CONTENT_URI.asSyncAdapter())
                .withValues(values)
                .withValue(Data.MIMETYPE, mimeType)
                .withValue(Data.IS_READ_ONLY, card.readOnly.toInt())
            if (id == null) insert.withValueBackReference(Data.RAW_CONTACT_ID, 0) else insert.withValue(Data.RAW_CONTACT_ID, id)
            ops.add(insert.build())
        }

        return runCatching {
            val results = resolver.applyBatch(ContactsContract.AUTHORITY, ops)
            id ?: ContentUris.parseId(results[0].uri!!)
        }.onFailure { Log.w(TAG, "contact not written: ${it.javaClass.simpleName}") }.getOrNull()
    }

    // --- data rows -------------------------------------------------------------

    private fun dataRows(contact: LocalContact): List<Pair<String, ContentValues>> {
        val rows = ArrayList<Pair<String, ContentValues>>()
        fun row(mimeType: String, vararg columns: Pair<String, Any?>) {
            val values = ContentValues()
            for ((column, value) in columns) {
                when (value) {
                    null -> Unit
                    is Int -> values.put(column, value)
                    is ByteArray -> values.put(column, value)
                    else -> values.put(column, value.toString())
                }
            }
            if (values.size() > 0) rows.add(mimeType to values)
        }

        row(
            StructuredName.CONTENT_ITEM_TYPE,
            StructuredName.DISPLAY_NAME to contact.displayName,
            StructuredName.FAMILY_NAME to contact.family,
            StructuredName.GIVEN_NAME to contact.given,
            StructuredName.MIDDLE_NAME to contact.middle,
            StructuredName.PREFIX to contact.prefix,
            StructuredName.SUFFIX to contact.suffix,
            StructuredName.PHONETIC_GIVEN_NAME to contact.phoneticGiven,
            StructuredName.PHONETIC_MIDDLE_NAME to contact.phoneticMiddle,
            StructuredName.PHONETIC_FAMILY_NAME to contact.phoneticFamily
        )
        for (phone in contact.phones) {
            row(Phone.CONTENT_ITEM_TYPE, Phone.NUMBER to phone.number, Phone.TYPE to phone.androidType)
        }
        for (email in contact.emails) {
            row(Email.CONTENT_ITEM_TYPE, Email.ADDRESS to email.address, Email.TYPE to email.androidType)
        }
        if (contact.organization != null || contact.department != null || contact.jobTitle != null) {
            row(
                Organization.CONTENT_ITEM_TYPE,
                Organization.COMPANY to contact.organization,
                Organization.DEPARTMENT to contact.department,
                Organization.TITLE to contact.jobTitle
            )
        }
        for (postal in contact.postals) {
            row(
                StructuredPostal.CONTENT_ITEM_TYPE,
                StructuredPostal.STREET to postal.street,
                StructuredPostal.POBOX to postal.poBox,
                StructuredPostal.NEIGHBORHOOD to postal.neighborhood,
                StructuredPostal.CITY to postal.city,
                StructuredPostal.REGION to postal.region,
                StructuredPostal.POSTCODE to postal.postcode,
                StructuredPostal.COUNTRY to postal.country,
                StructuredPostal.TYPE to postal.androidType
            )
        }
        contact.note?.let { row(Note.CONTENT_ITEM_TYPE, Note.NOTE to it) }
        contact.nickname?.let { row(Nickname.CONTENT_ITEM_TYPE, Nickname.NAME to it) }
        for (url in contact.urls) {
            row(Website.CONTENT_ITEM_TYPE, Website.URL to url, Website.TYPE to Website.TYPE_OTHER)
        }
        contact.photo?.let { row(Photo.CONTENT_ITEM_TYPE, Photo.PHOTO to it) }
        return rows
    }

    // --- helpers ---------------------------------------------------------------

    private fun thumbnail(id: Long): ByteArray? = resolver.query(
        Data.CONTENT_URI.asSyncAdapter(),
        arrayOf(Photo.PHOTO),
        "${Data.RAW_CONTACT_ID}=? AND ${Data.MIMETYPE}=?",
        arrayOf(id.toString(), Photo.CONTENT_ITEM_TYPE),
        null
    )?.use { cursor -> if (cursor.moveToFirst()) cursor.getBlob(0) else null }

    private fun Boolean.toInt() = if (this) 1 else 0

    private fun rawContactUri(id: Long): Uri = ContentUris.withAppendedId(RawContacts.CONTENT_URI, id).asSyncAdapter()

    private fun Uri.asSyncAdapter(): Uri = buildUpon()
        .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(RawContacts.ACCOUNT_NAME, account.name)
        .appendQueryParameter(RawContacts.ACCOUNT_TYPE, account.type)
        .build()

    companion object {
        private const val TAG = "M9BoxContactsStore"
        private const val NOT_PENDING = "${RawContacts.DIRTY}=0 AND ${RawContacts.DELETED}=0"

        // RawContacts columns the platform reserves for the sync adapter (SYNC1 is the etag).
        /** [photoFingerprint] at the last sync. */
        const val PHOTO_MARK = RawContacts.SYNC2

        /** 1 = the server does not let this user change the contact. */
        const val READ_ONLY = RawContacts.SYNC3

        /** File name chosen for a contact still to be uploaded for the first time. */
        const val UPLOAD_NAME = RawContacts.SYNC4
    }
}
