package com.friday.assistant.tools.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class ContactMatch(
    val displayName: String,
    val phoneNumber: String,
    val phoneTypeLabel: String
)

data class EmailContactMatch(
    val displayName: String,
    val emailAddress: String,
    val emailTypeLabel: String
)

data class DetailedContactMatch(
    val contactId: Long,
    val displayName: String,
    val phoneNumbers: List<String>,
    val emails: List<String>,
    val lookupUri: Uri?
)

sealed interface ContactResolutionResult {
    data class SingleMatch(val match: ContactMatch) : ContactResolutionResult
    data class MultipleMatches(val matches: List<ContactMatch>) : ContactResolutionResult
    data class NotFound(val reason: String) : ContactResolutionResult
    data object PermissionMissing : ContactResolutionResult
}

sealed interface EmailResolutionResult {
    data class SingleMatch(val match: EmailContactMatch) : EmailResolutionResult
    data class MultipleMatches(val matches: List<EmailContactMatch>) : EmailResolutionResult
    data class NotFound(val reason: String) : EmailResolutionResult
    data object PermissionMissing : EmailResolutionResult
}

@Singleton
class ContactsLookupHelper @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun hasContactsPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    suspend fun resolvePhoneContact(query: String): ContactResolutionResult = withContext(Dispatchers.IO) {
        if (!hasContactsPermission()) {
            return@withContext ContactResolutionResult.PermissionMissing
        }
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext ContactResolutionResult.NotFound("No contact name provided")
        }

        val matches = LinkedHashMap<String, ContactMatch>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        val selectionArgs = arrayOf("%$cleanQuery%")

        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val typeIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.TYPE)
                val labelIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.LABEL)

                while (cursor.moveToNext() && matches.size < 10) {
                    val name = cursor.getString(nameIdx)?.trim().orEmpty()
                    val rawNumber = cursor.getString(numIdx)?.trim().orEmpty()
                    val normalizedNumber = rawNumber.replace(Regex("[\\s\\-()]"), "")
                    if (name.isEmpty() || normalizedNumber.isEmpty()) continue
                    val typeInt = cursor.getInt(typeIdx)
                    val customLabel = cursor.getString(labelIdx)
                    val typeLabel = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                        context.resources,
                        typeInt,
                        customLabel
                    ).toString()
                    val dedupKey = "${name.lowercase()}|$normalizedNumber"
                    if (!matches.containsKey(dedupKey)) {
                        matches[dedupKey] = ContactMatch(
                            displayName = name,
                            phoneNumber = rawNumber,
                            phoneTypeLabel = typeLabel
                        )
                    }
                }
            }
        }

        val list = matches.values.toList()
        if (list.isEmpty()) {
            return@withContext ContactResolutionResult.NotFound("No contact matching \"$cleanQuery\"")
        }

        val exactNameMatches = list.filter { it.displayName.equals(cleanQuery, ignoreCase = true) }
        val narrowed = if (exactNameMatches.isNotEmpty()) exactNameMatches else list

        if (narrowed.size == 1) {
            ContactResolutionResult.SingleMatch(narrowed.first())
        } else {
            ContactResolutionResult.MultipleMatches(narrowed.take(5))
        }
    }

    suspend fun resolveEmailContact(query: String): EmailResolutionResult = withContext(Dispatchers.IO) {
        if (!hasContactsPermission()) {
            return@withContext EmailResolutionResult.PermissionMissing
        }
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext EmailResolutionResult.NotFound("No contact name provided")
        }

        val matches = LinkedHashMap<String, EmailContactMatch>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Email.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Email.ADDRESS,
            ContactsContract.CommonDataKinds.Email.TYPE,
            ContactsContract.CommonDataKinds.Email.LABEL
        )
        val selection = "${ContactsContract.CommonDataKinds.Email.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Email.ADDRESS} LIKE ?"
        val selectionArgs = arrayOf("%$cleanQuery%", "%$cleanQuery%")

        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${ContactsContract.CommonDataKinds.Email.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.DISPLAY_NAME)
                val emailIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.ADDRESS)
                val typeIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.TYPE)
                val labelIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.LABEL)

                while (cursor.moveToNext() && matches.size < 10) {
                    val name = cursor.getString(nameIdx)?.trim().orEmpty()
                    val email = cursor.getString(emailIdx)?.trim().orEmpty()
                    if (email.isEmpty()) continue
                    val typeInt = cursor.getInt(typeIdx)
                    val customLabel = cursor.getString(labelIdx)
                    val typeLabel = ContactsContract.CommonDataKinds.Email.getTypeLabel(
                        context.resources,
                        typeInt,
                        customLabel
                    ).toString()
                    val dedupKey = "${name.lowercase()}|${email.lowercase()}"
                    if (!matches.containsKey(dedupKey)) {
                        matches[dedupKey] = EmailContactMatch(
                            displayName = name.ifBlank { email },
                            emailAddress = email,
                            emailTypeLabel = typeLabel
                        )
                    }
                }
            }
        }

        val list = matches.values.toList()
        if (list.isEmpty()) {
            return@withContext EmailResolutionResult.NotFound("No email contact matching \"$cleanQuery\"")
        }
        val exact = list.filter { it.displayName.equals(cleanQuery, ignoreCase = true) }
        val narrowed = if (exact.isNotEmpty()) exact else list
        if (narrowed.size == 1) {
            EmailResolutionResult.SingleMatch(narrowed.first())
        } else {
            EmailResolutionResult.MultipleMatches(narrowed.take(5))
        }
    }

    suspend fun searchDetailed(query: String, limit: Int = 8): List<DetailedContactMatch> = withContext(Dispatchers.IO) {
        if (!hasContactsPermission() || query.isBlank()) return@withContext emptyList()
        val cleanQuery = query.trim()
        val byContactId = LinkedHashMap<Long, MutableDetailedContact>()

        runCatching {
            context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(
                    ContactsContract.Contacts._ID,
                    ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                    ContactsContract.Contacts.LOOKUP_KEY
                ),
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} LIKE ?",
                arrayOf("%$cleanQuery%"),
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(ContactsContract.Contacts._ID)
                val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                val keyIdx = cursor.getColumnIndexOrThrow(ContactsContract.Contacts.LOOKUP_KEY)
                while (cursor.moveToNext() && byContactId.size < limit) {
                    val id = cursor.getLong(idIdx)
                    val name = cursor.getString(nameIdx)?.trim().orEmpty()
                    val lookupKey = cursor.getString(keyIdx)
                    val uri = if (!lookupKey.isNullOrBlank()) {
                        ContactsContract.Contacts.getLookupUri(id, lookupKey)
                    } else null
                    if (name.isNotBlank()) {
                        byContactId[id] = MutableDetailedContact(id, name, uri)
                    }
                }
            }

            if (byContactId.isNotEmpty()) {
                context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                    ),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    val cidIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                    val numIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    while (cursor.moveToNext()) {
                        val cid = cursor.getLong(cidIdx)
                        val holder = byContactId[cid] ?: continue
                        val num = cursor.getString(numIdx)?.trim().orEmpty()
                        if (num.isNotBlank() && num !in holder.phones) holder.phones += num
                    }
                }

                context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Email.ADDRESS
                    ),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    val cidIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.CONTACT_ID)
                    val emailIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.ADDRESS)
                    while (cursor.moveToNext()) {
                        val cid = cursor.getLong(cidIdx)
                        val holder = byContactId[cid] ?: continue
                        val addr = cursor.getString(emailIdx)?.trim().orEmpty()
                        if (addr.isNotBlank() && addr !in holder.emails) holder.emails += addr
                    }
                }
            }
        }

        byContactId.values.map {
            DetailedContactMatch(
                contactId = it.contactId,
                displayName = it.displayName,
                phoneNumbers = it.phones.toList(),
                emails = it.emails.toList(),
                lookupUri = it.lookupUri
            )
        }
    }

    private data class MutableDetailedContact(
        val contactId: Long,
        val displayName: String,
        val lookupUri: Uri?,
        val phones: MutableList<String> = mutableListOf(),
        val emails: MutableList<String> = mutableListOf()
    )
}
