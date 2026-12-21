package com.friday.assistant.tools.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/** Opens a conversation only; never supplies message text or taps Send. */
@Singleton
class OpenWhatsAppChatTool @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val contactsLookup: ContactsLookupHelper
) : FridayTool {
    override val name = "open_whatsapp_chat"
    override val description = "Open a WhatsApp chat by saved contact name or international phone number without sending a message."
    override val jsonSchema = objectSchema(properties = mapOf(
        "contact_query" to stringProp("Saved contact name"),
        "phone_number" to stringProp("International phone number including country code"),
        "resolved_name" to stringProp("Resolved contact display name")
    ))
    override val riskLevel = RiskLevel.LOW
    override val actionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions = emptyList<String>()
    override val timeoutMs = 8_000L

    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
        if (!args.str("phone_number").isNullOrBlank()) {
            return ToolPreparationResult(true, args)
        }
        val query = args.str("contact_query")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return ToolPreparationResult(false, args, failureMessage = "Whose WhatsApp chat should I open?")
        fun resolved(match: ContactMatch) = buildJsonObject {
            put("phone_number", match.phoneNumber)
            put("resolved_name", match.displayName)
        }
        return when (val result = contactsLookup.resolvePhoneContact(query)) {
            ContactResolutionResult.PermissionMissing ->
                ToolPreparationResult(false, args, failureMessage = "Grant Contacts permission or provide an international phone number to open the chat.")
            is ContactResolutionResult.NotFound ->
                ToolPreparationResult(false, args, failureMessage = "No saved contact matches $query.")
            is ContactResolutionResult.SingleMatch -> ToolPreparationResult(true, resolved(result.match))
            is ContactResolutionResult.MultipleMatches -> ToolPreparationResult(
                false, args,
                readBackPrompt = "Several contacts match $query. Choose whose chat to open.",
                candidates = result.matches.mapIndexed { index, match ->
                    ToolCandidate("chat_$index", match.displayName, match.phoneTypeLabel, resolved(match))
                }
            )
        }
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val digits = args.str("phone_number").orEmpty().filter(Char::isDigit)
        if (digits.length !in 7..15) {
            return ToolExecutionResult(false, """{"success":false,"status":"FAILED"}""", "I need a valid international phone number for that chat.")
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits"))
            .setPackage("com.whatsapp")
        val label = "WhatsApp chat with ${args.str("resolved_name") ?: "the selected contact"}"
        return ActivityLaunchHelper.launch(
            context = context,
            label = label,
            packageName = "com.whatsapp",
            intent = intent,
            notificationId = 4203
        ).toToolResult()
    }

    override suspend fun verify(result: ToolExecutionResult) =
        ToolVerificationResult(result.success, result.spokenSummary)
}
