package com.friday.assistant.tools.core

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.telecom.TelecomManager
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
class CallContactTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val contactsLookup: ContactsLookupHelper
) : FridayTool {

    override val name: String = "place_call"
    override val description: String = "Place a phone call to a contact or phone number. Always requires user confirmation and disambiguates multiple contact matches."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "contact_query" to stringProp("Contact name to search"),
            "phone_number" to stringProp("Direct phone number (e.g. +919876543210)"),
            "resolved_name" to stringProp("Resolved display name after contact lookup")
        )
    )
    override val riskLevel: RiskLevel = RiskLevel.HIGH
    override val actionCategory: ActionCategory = ActionCategory.CALL
    override val requiredPermissions: List<String> = listOf(
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.CALL_PHONE
    )
    override val allowsDegradedPermissionExecution: Boolean = true
    override val timeoutMs: Long = 10_000L

    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
        val directNumber = args.str("phone_number")
        val resolvedName = args.str("resolved_name")
        val query = args.str("contact_query")

        if (!directNumber.isNullOrBlank()) {
            val label = resolvedName ?: directNumber
            val summary = if (resolvedName != null) "Call $resolvedName ($directNumber)" else "Call $directNumber"
            return ToolPreparationResult(
                readyToConfirmOrExecute = true,
                resolvedArgs = buildJsonObject {
                    put("phone_number", directNumber)
                    if (resolvedName != null) put("resolved_name", resolvedName)
                },
                confirmationSummary = summary,
                readBackPrompt = "Should I call $label? Say yes or tap Confirm."
            )
        }

        if (query.isNullOrBlank()) {
            return ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "Who would you like me to call?"
            )
        }

        return when (val lookup = contactsLookup.resolvePhoneContact(query)) {
            is ContactResolutionResult.PermissionMissing -> ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "Contacts permission is not granted. Please grant Contacts permission in Permissions or provide the phone number."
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
                    },
                    confirmationSummary = "Call ${match.displayName} (${match.phoneNumber})",
                    readBackPrompt = "Should I call ${match.displayName}, ${match.phoneTypeLabel}? Say yes or tap Confirm."
                )
            }
            is ContactResolutionResult.MultipleMatches -> ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                confirmationSummary = "Multiple contacts match \"$query\". Tap the contact to call:",
                readBackPrompt = "I found ${lookup.matches.size} contacts matching $query. Please tap who you want to call.",
                candidates = lookup.matches.mapIndexed { idx, match ->
                    ToolCandidate(
                        id = "call_${idx}_${match.phoneNumber}",
                        displayTitle = match.displayName,
                        subtitle = "${match.phoneTypeLabel}: ${match.phoneNumber}",
                        patchedArgs = buildJsonObject {
                            put("phone_number", match.phoneNumber)
                            put("resolved_name", match.displayName)
                        }
                    )
                }
            )
        }
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val number = args.str("phone_number")
            ?: return ToolExecutionResult(false, """{"success":false,"error":"Missing phone_number"}""", "No phone number to call.")
        val label = args.str("resolved_name") ?: number
        val telUri = Uri.fromParts("tel", number, null)

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return try {
                val telecom = context.getSystemService(TelecomManager::class.java)
                if (telecom != null) {
                    telecom.placeCall(telUri, null)
                } else {
                    val callIntent = Intent(Intent.ACTION_CALL, telUri)
                    val outcome = ActivityLaunchHelper.launch(
                        context = context,
                        label = "call to $label",
                        packageName = null,
                        intent = callIntent,
                        notificationId = 4212
                    )
                    if (!outcome.succeeded) return outcome.toToolResult(mapOf("dialed" to number, "recipient" to label))
                }
                ToolExecutionResult(
                    success = true,
                    outputJson = buildJsonObject {
                        put("success", true)
                        put("status", LaunchStatus.DISPATCHED.name)
                        put("dialed", number)
                        put("recipient", label)
                        put("directCall", true)
                        put("placedCall", true)
                    }.toString(),
                    spokenSummary = "Calling $label."
                )
            } catch (t: Throwable) {
                SafeLog.e(TAG, "Direct call failed", t)
                openDialerFallback(telUri, label, number)
            }
        }

        return openDialerFallback(telUri, label, number)
    }

    private fun openDialerFallback(telUri: Uri, label: String, number: String): ToolExecutionResult {
        val dialIntent = Intent(Intent.ACTION_DIAL, telUri)
        val outcome = ActivityLaunchHelper.launch(
            context = context,
            label = "dialer for $label",
            packageName = null,
            intent = dialIntent,
            notificationId = 4213
        )
        return if (outcome.succeeded) {
            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("status", outcome.status.name)
                    put("dialed", number)
                    put("recipient", label)
                    put("directCall", false)
                    put("openedDialer", true)
                    put("note", "CALL_PHONE permission not granted; opened Dialer")
                }.toString(),
                spokenSummary = "Phone permission is not granted, so I opened the dialer for $label."
            )
        } else {
            outcome.toToolResult(mapOf("dialed" to number, "recipient" to label, "directCall" to "false"))
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    companion object {
        private const val TAG = "CallContactTool"
    }
}
