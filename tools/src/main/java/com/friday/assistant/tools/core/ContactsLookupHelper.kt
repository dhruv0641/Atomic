package com.friday.assistant.tools.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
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

sealed interface ContactResolutionResult {
    data class SingleMatch(val match: ContactMatch) : ContactResolutionResult
    data class MultipleMatches(val matches: List<ContactMatch>) : ContactResolutionResult
    data class NotFound(val reason: String) : ContactResolutionResult
    data object PermissionMissing : ContactResolutionResult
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

        // Prefer exact case-insensitive display-name matches if there are multiple contacts
        val exactNameMatches = list.filter { it.displayName.equals(cleanQuery, ignoreCase = true) }
        val narrowed = if (exactNameMatches.isNotEmpty()) exactNameMatches else list

        if (narrowed.size == 1) {
            ContactResolutionResult.SingleMatch(narrowed.first())
        } else {
            ContactResolutionResult.MultipleMatches(narrowed.take(5))
        }
    }
}
