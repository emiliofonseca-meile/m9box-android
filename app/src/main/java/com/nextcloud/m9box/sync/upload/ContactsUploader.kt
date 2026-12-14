/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Device -> server half of the contacts sync (v2). ContactsContract flags local
 * edits with RawContacts.DIRTY=1 and removals with DELETED=1; this drains them
 * into CardDAV (PUT with If-None-Match/If-Match, DELETE with If-Match).
 *
 * Only rows of the M9 Box account are ever read: a contact saved to Google or to
 * the phone itself belongs to another account and never leaves the device.
 */
package com.nextcloud.m9box.sync.upload

import android.accounts.Account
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
import com.nextcloud.m9box.sync.carddav.CardDavClient
import com.nextcloud.m9box.sync.carddav.CardDavException
import com.nextcloud.m9box.sync.store.AndroidContactsStore
import java.util.UUID

class ContactsUploader(
    private val context: Context,
    private val account: Account,
    private val client: CardDavClient
) {

    private val resolver = context.contentResolver

    /**
     * Push pending local contact changes. [newContactsBook] is where brand-new contacts land; null means there is
     * nowhere to create them, so they are left pending instead of failing the whole sync.
     *
     * A card the server refuses never stops the others, nor the pull that comes next. When retrying is pointless
     * (no permission, gone, or changed on the server meanwhile) the server's version wins.
     */
    fun push(newContactsBook: String?): Int {
        var pushed = 0
        for (row in localChanges()) {
            try {
                if (pushRow(row, newContactsBook)) pushed++
            } catch (error: CardDavException) {
                val serverWins = row.sourceId != null && error.code in SERVER_WINS
                Log.w(TAG, "contact ${row.id} refused (${error.code}); ${if (serverWins) "server wins" else "pending"}")
                if (serverWins) restoreFromServer(row)
            }
        }
        return pushed
    }

    private fun pushRow(row: RawContactRow, newContactsBook: String?): Boolean {
        // The file name of a new contact is stored before the upload. If the connection drops after the server saved
        // the card but before we hear about it, the retry finds that card instead of creating a second one.
        fun newHref(name: String) = newContactsBook?.let { "${it.trimEnd('/')}/$name.vcf" }

        if (row.deleted) {
            (row.sourceId ?: row.uploadName?.let(::newHref))?.let { client.deleteContact(it, row.etag) }
            hardDelete(row.id)
            return true
        }

        val isNew = row.sourceId == null
        val href = row.sourceId ?: newHref(row.uploadName ?: reserveUploadName(row.id)) ?: run {
            Log.w(TAG, "no writable address book; contact ${row.id} stays local")
            return false
        }

        val version = versionOf(row.id)
        val (contact, photoMark) = readContact(row)

        // Editing MERGES into the card on the server: the provider only holds the
        // fields the pull mapped, so rebuilding would drop BDAY, IMPP, CATEGORIES,
        // X-* and anything else the Box carries for this person.
        val vcf = if (isNew) {
            VCardBuilder.build(contact)
        } else {
            VCardBuilder.merge(client.getContact(href).vcard, contact, fromOlderVersion = row.photoMark == null)
        }

        val etag = try {
            client.putContact(href, vcf, ifMatch = row.etag, isNew = isNew)
        } catch (error: CardDavException) {
            if (!isNew || error.code != HTTP_PRECONDITION_FAILED) throw error
            return pushRow(row.copy(sourceId = href), newContactsBook) // our own earlier upload got there: update it
        }

        val synced = ContentValues().apply {
            put(RawContacts.SOURCE_ID, href)
            put(RawContacts.SYNC1, etag)
            // No mark on an edited row = synced by an older app version; leave it so the pull refreshes the contact.
            put(AndroidContactsStore.PHOTO_MARK, if (isNew || row.photoMark != null) photoMark else null)
            put(AndroidContactsStore.READ_ONLY, 0)
        }
        val done = ContentValues(synced).apply { put(RawContacts.DIRTY, 0) }
        // Edited again while we were uploading? Then it stays dirty and goes up on the next run.
        if (resolver.update(rawContactUri(row.id), done, "${RawContacts.VERSION}=?", arrayOf(version)) == 0) {
            resolver.update(rawContactUri(row.id), synced, null, null)
        }
        return true
    }

    // --- provider reads ---------------------------------------------------------

    private fun localChanges(): List<RawContactRow> {
        val rows = ArrayList<RawContactRow>()
        resolver.query(
            RawContacts.CONTENT_URI.asSyncAdapter(),
            arrayOf(
                RawContacts._ID,
                RawContacts.SOURCE_ID,
                RawContacts.SYNC1,
                RawContacts.DELETED,
                AndroidContactsStore.PHOTO_MARK,
                AndroidContactsStore.UPLOAD_NAME
            ),
            "${RawContacts.ACCOUNT_NAME}=? AND ${RawContacts.ACCOUNT_TYPE}=?" +
                " AND (${RawContacts.DIRTY}=1 OR ${RawContacts.DELETED}=1)",
            arrayOf(account.name, account.type),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                rows.add(
                    RawContactRow(
                        id = cursor.getLong(0),
                        sourceId = if (cursor.isNull(1)) null else cursor.getString(1),
                        etag = if (cursor.isNull(2)) null else cursor.getString(2),
                        deleted = cursor.getInt(3) == 1,
                        photoMark = cursor.getString(4),
                        uploadName = cursor.getString(5)
                    )
                )
            }
        }
        return rows
    }

    private fun versionOf(id: Long): String? =
        resolver.query(rawContactUri(id), arrayOf(RawContacts.VERSION), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    /** The full-size photo; the Data row only carries a thumbnail. */
    private fun displayPhoto(id: Long): ByteArray? = runCatching {
        val uri = Uri.withAppendedPath(
            ContentUris.withAppendedId(RawContacts.CONTENT_URI, id),
            RawContacts.DisplayPhoto.CONTENT_DIRECTORY
        )
        resolver.openAssetFileDescriptor(uri, "r")?.use { it.createInputStream().readBytes() }
    }.getOrNull()

    /** Fold every Data row of the raw contact into one [LocalContact], plus the fingerprint of its photo. */
    private fun readContact(row: RawContactRow): Pair<LocalContact, String> {
        var displayName: String? = null
        var given: String? = null
        var family: String? = null
        var middle: String? = null
        var prefix: String? = null
        var suffix: String? = null
        var phoneticGiven: String? = null
        var phoneticMiddle: String? = null
        var phoneticFamily: String? = null
        var organization: String? = null
        var department: String? = null
        var jobTitle: String? = null
        var note: String? = null
        var nickname: String? = null
        var thumbnail: ByteArray? = null
        val phones = ArrayList<LocalPhone>()
        val emails = ArrayList<LocalEmail>()
        val postals = ArrayList<LocalPostal>()
        val urls = ArrayList<String>()

        resolver.query(
            Data.CONTENT_URI.asSyncAdapter(),
            null,
            "${Data.RAW_CONTACT_ID}=?",
            arrayOf(row.id.toString()),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                when (cursor.string(Data.MIMETYPE)) {
                    StructuredName.CONTENT_ITEM_TYPE -> {
                        displayName = cursor.string(StructuredName.DISPLAY_NAME)
                        given = cursor.string(StructuredName.GIVEN_NAME)
                        family = cursor.string(StructuredName.FAMILY_NAME)
                        middle = cursor.string(StructuredName.MIDDLE_NAME)
                        prefix = cursor.string(StructuredName.PREFIX)
                        suffix = cursor.string(StructuredName.SUFFIX)
                        phoneticGiven = cursor.string(StructuredName.PHONETIC_GIVEN_NAME)
                        phoneticMiddle = cursor.string(StructuredName.PHONETIC_MIDDLE_NAME)
                        phoneticFamily = cursor.string(StructuredName.PHONETIC_FAMILY_NAME)
                    }

                    Phone.CONTENT_ITEM_TYPE -> cursor.string(Phone.NUMBER)?.let {
                        phones.add(LocalPhone(it, cursor.int(Phone.TYPE)))
                    }

                    Email.CONTENT_ITEM_TYPE -> cursor.string(Email.ADDRESS)?.let {
                        emails.add(LocalEmail(it, cursor.int(Email.TYPE)))
                    }

                    Organization.CONTENT_ITEM_TYPE -> {
                        organization = cursor.string(Organization.COMPANY)
                        department = cursor.string(Organization.DEPARTMENT)
                        jobTitle = cursor.string(Organization.TITLE)
                    }

                    StructuredPostal.CONTENT_ITEM_TYPE -> postals.add(
                        LocalPostal(
                            street = cursor.string(StructuredPostal.STREET),
                            city = cursor.string(StructuredPostal.CITY),
                            region = cursor.string(StructuredPostal.REGION),
                            postcode = cursor.string(StructuredPostal.POSTCODE),
                            country = cursor.string(StructuredPostal.COUNTRY),
                            poBox = cursor.string(StructuredPostal.POBOX),
                            neighborhood = cursor.string(StructuredPostal.NEIGHBORHOOD),
                            androidType = cursor.int(StructuredPostal.TYPE)
                        )
                    )

                    Note.CONTENT_ITEM_TYPE -> note = cursor.string(Note.NOTE)
                    Nickname.CONTENT_ITEM_TYPE -> nickname = cursor.string(Nickname.NAME)
                    Website.CONTENT_ITEM_TYPE -> cursor.string(Website.URL)?.let { urls.add(it) }
                    Photo.CONTENT_ITEM_TYPE -> thumbnail = cursor.blob(Photo.PHOTO)
                }
            }
        }

        val photoMark = photoFingerprint(thumbnail)
        val photoChanged = if (row.sourceId == null) {
            thumbnail != null
        } else {
            row.photoMark != null && row.photoMark != photoMark
        }

        val contact = LocalContact(
            // Reuse the resource name as UID for existing cards so the server keeps
            // the same object identity across updates.
            uid = row.sourceId?.substringAfterLast('/')?.removeSuffix(".vcf"),
            displayName = displayName,
            given = given,
            family = family,
            middle = middle,
            prefix = prefix,
            suffix = suffix,
            phones = phones,
            emails = emails,
            organization = organization,
            jobTitle = jobTitle,
            postals = postals,
            note = note,
            nickname = nickname,
            urls = urls,
            photo = if (photoChanged && thumbnail != null) displayPhoto(row.id) ?: thumbnail else null,
            photoChanged = photoChanged,
            phoneticGiven = phoneticGiven,
            phoneticMiddle = phoneticMiddle,
            phoneticFamily = phoneticFamily,
            department = department
        )
        return contact to photoMark
    }

    // --- provider writes --------------------------------------------------------

    private fun reserveUploadName(id: Long): String {
        val name = UUID.randomUUID().toString()
        resolver.update(
            rawContactUri(id), ContentValues().apply { put(AndroidContactsStore.UPLOAD_NAME, name) }, null, null
        )
        return name
    }

    /** Give up on the local change: without an etag (or without the row) the pull writes the server's version back. */
    private fun restoreFromServer(row: RawContactRow) {
        if (row.deleted) {
            hardDelete(row.id)
            return
        }
        val values = ContentValues().apply {
            put(RawContacts.DIRTY, 0)
            putNull(RawContacts.SYNC1)
        }
        resolver.update(rawContactUri(row.id), values, null, null)
    }

    private fun hardDelete(id: Long) {
        resolver.delete(rawContactUri(id), null, null)
    }

    private fun rawContactUri(id: Long): Uri =
        ContentUris.withAppendedId(RawContacts.CONTENT_URI, id).asSyncAdapter()

    private fun Uri.asSyncAdapter(): Uri = buildUpon()
        .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(RawContacts.ACCOUNT_NAME, account.name)
        .appendQueryParameter(RawContacts.ACCOUNT_TYPE, account.type)
        .build()

    private fun android.database.Cursor.string(column: String): String? {
        val index = getColumnIndex(column)
        return if (index < 0 || isNull(index)) null else getString(index).takeIf { it.isNotBlank() }
    }

    private fun android.database.Cursor.int(column: String): Int {
        val index = getColumnIndex(column)
        return if (index < 0 || isNull(index)) 0 else getInt(index)
    }

    private fun android.database.Cursor.blob(column: String): ByteArray? {
        val index = getColumnIndex(column)
        return if (index < 0 || isNull(index)) null else getBlob(index)
    }

    companion object {
        private const val TAG = "M9BoxContactsPush"
        private const val HTTP_PRECONDITION_FAILED = 412
        private val SERVER_WINS = setOf(403, 404, HTTP_PRECONDITION_FAILED)
    }
}

/** One RawContacts row with only the sync bookkeeping columns. */
data class RawContactRow(
    val id: Long,
    val sourceId: String?,
    val etag: String?,
    val deleted: Boolean,
    val photoMark: String?,
    val uploadName: String?
)
