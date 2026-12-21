package com.friday.assistant.tools.core

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolPreparationResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ContactsTool @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val contactsLookup: ContactsLookupHelper
) : FridayTool {

    override val name: String = "manage_contacts"
    override val description: String = "Search contacts (phones and emails) or open a confirmed draft to create or update a contact."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "action" to stringProp("Operation: search, create_draft, or edit_draft", listOf("search", "create_draft", "edit_draft")),
            "query" to stringProp("Contact name or email query"),
            "name" to stringProp("Display name for create_draft"),
            "phone_number" to stringProp("Phone number for create_draft/edit_draft"),
            "email" to stringProp("Email address for create_draft/edit_draft")
        ),
        required = listOf("action")
    )
    override val riskLevel: RiskLevel = RiskLevel.READ
    override val actionCategory: ActionCategory = ActionCategory.READ_INFO
    override val requiredPermissions: List<String> = listOf(Manifest.permission.READ_CONTACTS)
    override val allowsDegradedPermissionExecution: Boolean = true
    override val timeoutMs: Long = 5_000L

    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
        val action = (args.str("action") ?: "search").lowercase()
        if (action == "create_draft" || action == "edit_draft") {
            val name = args.str("name") ?: args.str("query") ?: "New contact"
            val phone = args.str("phone_number")
            val email = args.str("email")
            val desc = listOfNotNull(
                name,
                phone?.let { "phone $it" },
                email?.let { "email $it" }
            ).joinToString(", ")
            return ToolPreparationResult(
                readyToConfirmOrExecute = true,
                resolvedArgs = args,
                confirmationSummary = "Open Contacts editor for $desc",
                readBackPrompt = "Open Contacts editor for $desc? Say yes or tap Confirm.",
                forceConfirmation = true
            )
        }
        return ToolPreparationResult(readyToConfirmOrExecute = true, resolvedArgs = args)
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val action = (args.str("action") ?: "search").lowercase()
        return when (action) {
            "search" -> searchContacts(args.str("query").orEmpty())
            "create_draft", "edit_draft" -> openContactEditor(action, args)
            else -> ToolExecutionResult(false, """{"success":false,"error":"Unsupported contacts action"}""", "Unsupported contacts action.")
        }
    }

    private suspend fun searchContacts(query: String): ToolExecutionResult {
        if (!contactsLookup.hasContactsPermission()) {
            return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"READ_CONTACTS permission not granted"}""",
                spokenSummary = "Contacts permission is not granted. Enable it in Permissions to look up contacts."
            )
        }
        if (query.isBlank()) {
            return ToolExecutionResult(false, """{"success":false,"error":"Missing contact query"}""", "Who should I look up in your contacts?")
        }
        val matches = contactsLookup.searchDetailed(query)
        if (matches.isEmpty()) {
            return ToolExecutionResult(
                success = true,
                outputJson = """{"success":true,"count":0,"contacts":[]}""",
                spokenSummary = "No contacts found matching $query."
            )
        }
        val contactsJson = matches.map { m ->
            buildJsonObject {
                put("displayName", m.displayName)
                put("phones", JsonArray(m.phoneNumbers.map(::JsonPrimitive)))
                put("emails", JsonArray(m.emails.map(::JsonPrimitive)))
                m.lookupUri?.let { put("lookupUri", it.toString()) }
            }
        }
        val spoken = matches.take(2).joinToString(" ") { m ->
            val details = (m.phoneNumbers.take(1) + m.emails.take(1)).joinToString(", ")
            if (details.isBlank()) m.displayName else "${m.displayName}: $details."
        }
        return ToolExecutionResult(
            success = true,
            outputJson = buildJsonObject {
                put("success", true)
                put("count", matches.size)
                put("contacts", JsonArray(contactsJson))
            }.toString(),
            spokenSummary = spoken
        )
    }

    private suspend fun openContactEditor(action: String, args: JsonObject): ToolExecutionResult {
        val name = args.str("name") ?: args.str("query")
        val phone = args.str("phone_number")
        val email = args.str("email")

        val lookupUri: Uri? = if (action == "edit_draft" && !name.isNullOrBlank() && contactsLookup.hasContactsPermission()) {
            contactsLookup.searchDetailed(name, limit = 1).firstOrNull()?.lookupUri
        } else null

        return try {
            val intent = if (lookupUri != null) {
                Intent(Intent.ACTION_EDIT, lookupUri).apply {
                    if (!phone.isNullOrBlank()) putExtra(ContactsContract.Intents.Insert.PHONE, phone)
                    if (!email.isNullOrBlank()) putExtra(ContactsContract.Intents.Insert.EMAIL, email)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                Intent(ContactsContract.Intents.Insert.ACTION).apply {
                    type = ContactsContract.RawContacts.CONTENT_TYPE
                    if (!name.isNullOrBlank()) putExtra(ContactsContract.Intents.Insert.NAME, name)
                    if (!phone.isNullOrBlank()) putExtra(ContactsContract.Intents.Insert.PHONE, phone)
                    if (!email.isNullOrBlank()) putExtra(ContactsContract.Intents.Insert.EMAIL, email)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            val outcome = ActivityLaunchHelper.launch(
                context = context,
                label = "Contacts editor${name?.let { " for $it" } ?: ""}",
                packageName = null,
                intent = intent,
                notificationId = 4208
            )
            if (outcome.succeeded) {
                ToolExecutionResult(
                    success = true,
                    outputJson = buildJsonObject {
                        put("success", true)
                        put("status", outcome.status.name)
                        put("openedEditor", true)
                        if (name != null) put("name", name)
                    }.toString(),
                    spokenSummary = "Opened Contacts editor${name?.let { " for $it" } ?: ""}. Review and save to confirm."
                )
            } else {
                outcome.toToolResult()
            }
        } catch (t: Throwable) {
            ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"${t.message ?: "Contacts editor failed"}"}""",
                spokenSummary = "Could not open the Contacts editor."
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}
