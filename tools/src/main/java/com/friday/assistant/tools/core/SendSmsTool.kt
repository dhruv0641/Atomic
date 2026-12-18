package com.friday.assistant.tools.core

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolCandidate
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolPreparationResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SendSmsTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val contactsLookup: ContactsLookupHelper
) : FridayTool {

    override val name: String = "send_sms"
    override val description: String = "Send an SMS text message to a contact or phone number. Always requires user confirmation after read-back."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "recipient_query" to stringProp("Contact name"),
            "phone_number" to stringProp("Direct phone number"),
            "resolved_name" to stringProp("Resolved display name"),
            "message" to stringProp("SMS body text")
        ),
        required = listOf("message")
    )
    override val riskLevel: RiskLevel = RiskLevel.HIGH
    override val actionCategory: ActionCategory = ActionCategory.SEND_MESSAGE
    override val requiredPermissions: List<String> = listOf(
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.SEND_SMS
    )
    override val allowsDegradedPermissionExecution: Boolean = true
    override val timeoutMs: Long = 10_000L

    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
        val message = args.str("message")
            ?: return ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "What message would you like to send?"
            )
        val directNumber = args.str("phone_number")
        val resolvedName = args.str("resolved_name")
        val query = args.str("recipient_query")

        if (!directNumber.isNullOrBlank()) {
            val label = resolvedName ?: directNumber
            val summary = "Send SMS to $label ($directNumber): \"$message\""
            return ToolPreparationResult(
                readyToConfirmOrExecute = true,
                resolvedArgs = buildJsonObject {
                    put("phone_number", directNumber)
                    if (resolvedName != null) put("resolved_name", resolvedName)
                    put("message", message)
                },
                confirmationSummary = summary,
                readBackPrompt = "Send SMS to $label saying: $message. Should I send it? Say yes or tap Confirm."
            )
        }

        if (query.isNullOrBlank()) {
            return ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "Who should receive the SMS?"
            )
        }

        return when (val lookup = contactsLookup.resolvePhoneContact(query)) {
            is ContactResolutionResult.PermissionMissing -> ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "Contacts permission is not granted. Please grant Contacts permission or specify a phone number."
            )
            is ContactResolutionResult.NotFound -> ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "No contact found matching $query."
            )
            is ContactResolutionResult.SingleMatch -> {
                val match = lookup.match
                ToolPreparationResult(
                    readyToConfirmOrExecute = true,
                    resolvedArgs = buildJsonObject {
                        put("phone_number", match.phoneNumber)
                        put("resolved_name", match.displayName)
                        put("message", message)
                    },
                    confirmationSummary = "Send SMS to ${match.displayName} (${match.phoneNumber}): \"$message\"",
                    readBackPrompt = "Send SMS to ${match.displayName} saying: $message. Should I send it? Say yes or tap Confirm."
                )
            }
            is ContactResolutionResult.MultipleMatches -> ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                confirmationSummary = "Multiple contacts match \"$query\". Tap the recipient:",
                readBackPrompt = "I found ${lookup.matches.size} contacts matching $query. Please tap who to text.",
                candidates = lookup.matches.mapIndexed { idx, match ->
                    ToolCandidate(
                        id = "sms_${idx}_${match.phoneNumber}",
                        displayTitle = match.displayName,
                        subtitle = "${match.phoneTypeLabel}: ${match.phoneNumber}",
                        patchedArgs = buildJsonObject {
                            put("phone_number", match.phoneNumber)
                            put("resolved_name", match.displayName)
                            put("message", message)
                        }
                    )
                }
            )
        }
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val number = args.str("phone_number")
            ?: return ToolExecutionResult(false, """{"success":false,"error":"Missing phone_number"}""", "No recipient phone number.")
        val message = args.str("message")
            ?: return ToolExecutionResult(false, """{"success":false,"error":"Missing message"}""", "Message body is empty.")
        val label = args.str("resolved_name") ?: number

        val hasSendSms = ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) ==
            PackageManager.PERMISSION_GRANTED

        if (hasSendSms) {
            return try {
                val smsManager = context.getSystemService(SmsManager::class.java)
                    ?: error("SmsManager unavailable")
                val parts = smsManager.divideMessage(message)
                if (parts.size > 1) {
                    smsManager.sendMultipartTextMessage(number, null, parts, null, null)
                } else {
                    smsManager.sendTextMessage(number, null, message, null, null)
                }
                ToolExecutionResult(
                    success = true,
                    outputJson = buildJsonObject {
                        put("success", true)
                        put("recipient", label)
                        put("phoneNumber", number)
                        put("sentDirectly", true)
                        put("dispatchedToCarrier", true)
                    }.toString(),
                    spokenSummary = "SMS handed off to carrier for $label."
                )
            } catch (t: Throwable) {
                SafeLog.e(TAG, "Direct SMS failed", t)
                openSmsDraftFallback(number, label, message)
            }
        }

        return openSmsDraftFallback(number, label, message)
    }

    private fun openSmsDraftFallback(number: String, label: String, message: String): ToolExecutionResult {
        return try {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number)}")).apply {
                putExtra("sms_body", message)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("recipient", label)
                    put("phoneNumber", number)
                    put("sentDirectly", false)
                    put("dispatchedToCarrier", false)
                    put("openedDraft", true)
                    put("note", "SEND_SMS permission not granted; opened SMS draft")
                }.toString(),
                spokenSummary = "SMS permission is not granted, so I opened a draft message for $label."
            )
        } catch (t: Throwable) {
            ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "SMS draft error")
                }.toString(),
                spokenSummary = "Could not send or draft SMS to $label."
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    companion object {
        private const val TAG = "SendSmsTool"
    }
}
