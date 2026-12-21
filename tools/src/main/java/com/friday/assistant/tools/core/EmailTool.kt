package com.friday.assistant.tools.core

import android.Manifest
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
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
class EmailTool @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val contactsLookup: ContactsLookupHelper
) : FridayTool {

    override val name: String = "manage_email"
    override val description: String =
        "Draft or prepare an email (with optional content:// attachment) in the user's email app, with explicit contact disambiguation and confirmation before sending."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "action" to stringProp("Operation: draft or send", listOf("draft", "send")),
            "recipient_query" to stringProp("Recipient name to resolve from Contacts"),
            "to_email" to stringProp("Direct recipient email address"),
            "resolved_name" to stringProp("Resolved contact display name"),
            "subject" to stringProp("Email subject line"),
            "body" to stringProp("Email body content"),
            "attachment_uri" to stringProp("Optional content:// URI of file to attach")
        ),
        required = listOf("subject", "body")
    )
    override val riskLevel: RiskLevel = RiskLevel.HIGH
    override val actionCategory: ActionCategory = ActionCategory.SEND_MESSAGE
    override val requiredPermissions: List<String> = listOf(Manifest.permission.READ_CONTACTS)
    override val allowsDegradedPermissionExecution: Boolean = true
    override val executionStrategy: String = "android_email_client_handoff"
    override val verificationStrategy: String = "email_client_handoff_verify"
    override val knownLimitations: List<String> = listOf(
        "Without a configured OAuth Gmail transport, Friday prepares and hands off the email compose intent to the user's email app (recorded as HANDOFF, never falsely claiming server delivery)."
    )
    override val timeoutMs: Long = 10_000L

    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
        val action = (args.str("action") ?: "draft").lowercase()
        val subject = args.str("subject") ?: "(No subject)"
        val body = args.str("body")
            ?: return ToolPreparationResult(false, args, failureMessage = "What should the email say?")
        val directEmail = args.str("to_email")?.trim()
        val resolvedName = args.str("resolved_name")?.trim()
        val query = args.str("recipient_query")?.trim()
        val attachmentUri = args.str("attachment_uri")?.trim()

        if (!attachmentUri.isNullOrBlank() && attachmentUri.toUri().scheme != "content") {
            return ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "Only safe Android content:// URIs can be attached to emails."
            )
        }

        if (!directEmail.isNullOrBlank()) {
            if (!EMAIL_REGEX.matches(directEmail)) {
                return ToolPreparationResult(
                    readyToConfirmOrExecute = false,
                    resolvedArgs = args,
                    failureMessage = "'$directEmail' does not look like a valid email address."
                )
            }
            val label = resolvedName ?: directEmail
            val attachDesc = if (!attachmentUri.isNullOrBlank()) " with attachment" else ""
            val actionVerb = if (action == "send") "Prepare & open email to send" else "Open email draft"
            return ToolPreparationResult(
                readyToConfirmOrExecute = true,
                resolvedArgs = buildJsonObject {
                    put("action", action)
                    put("to_email", directEmail)
                    if (resolvedName != null) put("resolved_name", resolvedName)
                    put("subject", subject)
                    put("body", body)
                    if (!attachmentUri.isNullOrBlank()) put("attachment_uri", attachmentUri)
                },
                confirmationSummary = "$actionVerb to $label ($directEmail)$attachDesc | Subject: \"$subject\"",
                readBackPrompt = "Prepare email to $label with subject \"$subject\"$attachDesc. Should I open the email compose screen? Say yes or tap Confirm.",
                forceConfirmation = true
            )
        }

        if (query.isNullOrBlank()) {
            return ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "Who should receive the email? Provide a contact name or email address."
            )
        }

        return when (val lookup = contactsLookup.resolveEmailContact(query)) {
            is EmailResolutionResult.PermissionMissing -> ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "Contacts permission is not granted. Please grant Contacts permission or provide an email address."
            )
            is EmailResolutionResult.NotFound -> ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "No email address found for contact '$query'."
            )
            is EmailResolutionResult.SingleMatch -> {
                val match = lookup.match
                val attachDesc = if (!attachmentUri.isNullOrBlank()) " with attachment" else ""
                ToolPreparationResult(
                    readyToConfirmOrExecute = true,
                    resolvedArgs = buildJsonObject {
                        put("action", action)
                        put("to_email", match.emailAddress)
                        put("resolved_name", match.displayName)
                        put("subject", subject)
                        put("body", body)
                        if (!attachmentUri.isNullOrBlank()) put("attachment_uri", attachmentUri)
                    },
                    confirmationSummary = "Email to ${match.displayName} (${match.emailAddress})$attachDesc | Subject: \"$subject\"",
                    readBackPrompt = "Prepare email to ${match.displayName} (${match.emailAddress}) with subject \"$subject\"$attachDesc. Should I proceed? Say yes or tap Confirm.",
                    forceConfirmation = true
                )
            }
            is EmailResolutionResult.MultipleMatches -> ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                confirmationSummary = "Multiple email addresses match '$query'. Tap the recipient:",
                readBackPrompt = "I found ${lookup.matches.size} email contacts matching $query. Please tap who to email.",
                candidates = lookup.matches.mapIndexed { idx, match ->
                    ToolCandidate(
                        id = "email_${idx}_${match.emailAddress}",
                        displayTitle = match.displayName,
                        subtitle = "${match.emailTypeLabel}: ${match.emailAddress}",
                        patchedArgs = buildJsonObject {
                            put("action", action)
                            put("to_email", match.emailAddress)
                            put("resolved_name", match.displayName)
                            put("subject", subject)
                            put("body", body)
                            if (!attachmentUri.isNullOrBlank()) put("attachment_uri", attachmentUri)
                        }
                    )
                }
            )
        }
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val toEmail = args.str("to_email")
            ?: return ToolExecutionResult(false, """{"success":false,"error":"Missing to_email"}""", "Missing recipient email address.")
        val label = args.str("resolved_name") ?: toEmail
        val subject = args.str("subject") ?: "(No subject)"
        val body = args.str("body").orEmpty()
        val attachmentUriRaw = args.str("attachment_uri")
        val attachmentUri = attachmentUriRaw?.takeIf { it.isNotBlank() }?.toUri()

        return try {
            val intent = if (attachmentUri != null) {
                Intent(Intent.ACTION_SEND).apply {
                    type = context.contentResolver.getType(attachmentUri) ?: "application/octet-stream"
                    putExtra(Intent.EXTRA_EMAIL, arrayOf(toEmail))
                    putExtra(Intent.EXTRA_SUBJECT, subject)
                    putExtra(Intent.EXTRA_TEXT, body)
                    putExtra(Intent.EXTRA_STREAM, attachmentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_SENDTO).apply {
                    data = "mailto:".toUri()
                    putExtra(Intent.EXTRA_EMAIL, arrayOf(toEmail))
                    putExtra(Intent.EXTRA_SUBJECT, subject)
                    putExtra(Intent.EXTRA_TEXT, body)
                }
            }

            // Prefer Gmail if installed and able to handle the intent
            val gmailPkg = "com.google.android.gm"
            val gmailIntent = Intent(intent).apply { setPackage(gmailPkg) }
            val launchIntent = if (gmailIntent.resolveActivity(context.packageManager) != null) {
                gmailIntent.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            } else {
                Intent.createChooser(intent, "Send email to $label").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (attachmentUri != null) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }

            val outcome = ActivityLaunchHelper.launch(
                context = context,
                label = "email draft to $label",
                packageName = if (launchIntent.`package` == gmailPkg) gmailPkg else null,
                intent = launchIntent,
                notificationId = 4215
            )
            if (outcome.succeeded) {
                ToolExecutionResult(
                    success = true,
                    outputJson = buildJsonObject {
                        put("success", true)
                        put("status", outcome.status.name)
                        put("recipient", label)
                        put("toEmail", toEmail)
                        put("subject", subject)
                        put("hasAttachment", attachmentUri != null)
                        put("openedDraft", true)
                        put("acceptedByProvider", false)
                    }.toString(),
                    spokenSummary = "Opened email draft to $label with subject \"$subject\". Review and tap Send in your email app."
                )
            } else {
                outcome.toToolResult(mapOf("recipient" to label, "toEmail" to toEmail, "subject" to subject))
            }
        } catch (t: Throwable) {
            SafeLog.w(TAG, "Email compose handoff failed: ${t.message}")
            ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "No email app available")
                }.toString(),
                spokenSummary = "Could not open an email app for $label."
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    companion object {
        private const val TAG = "EmailTool"
        private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
    }
}
