package com.friday.assistant.tools.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.friday.assistant.automation.ScreenActionType
import com.friday.assistant.automation.ScreenAutomationEngine
import com.friday.assistant.automation.SemanticSelector
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.core.safety.ScreenControlPolicy
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolCandidate
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolPreparationResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SocialMessageTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val contactsLookup: ContactsLookupHelper,
    private val settingsRepository: SettingsRepository,
    private val screenEngine: ScreenAutomationEngine
) : FridayTool {

    override val name: String = "social_message"
    override val description: String = "Draft or send (with confirmation) a message or post on WhatsApp, Instagram, or Facebook. Always requires user confirmation after read-back."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "platform" to stringProp("Target platform", enumValues = listOf("whatsapp", "instagram", "facebook")),
            "action" to stringProp("Action type", enumValues = listOf("send_message", "create_post", "draft")),
            "recipient_query" to stringProp("Recipient contact name (primarily for WhatsApp)"),
            "phone_number" to stringProp("Direct phone number for WhatsApp"),
            "resolved_name" to stringProp("Resolved recipient display name"),
            "message" to stringProp("Message or post body text")
        ),
        required = listOf("platform", "message")
    )
    override val riskLevel: RiskLevel = RiskLevel.HIGH
    override val actionCategory: ActionCategory = ActionCategory.SEND_MESSAGE
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 15_000L

    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
        val platform = args.str("platform")?.lowercase()
            ?: return ToolPreparationResult(false, args, failureMessage = "Specify platform: WhatsApp, Instagram, or Facebook.")
        if (platform !in setOf("whatsapp", "instagram", "facebook")) {
            return ToolPreparationResult(false, args, failureMessage = "Unsupported platform '$platform'. Use whatsapp, instagram, or facebook.")
        }
        val message = args.str("message")
            ?: return ToolPreparationResult(false, args, failureMessage = "What message or post text should I prepare?")
        val action = args.str("action")?.lowercase() ?: "send_message"

        if (platform == "whatsapp") {
            val directNumber = args.str("phone_number")
            val resolvedName = args.str("resolved_name")
            val recipientQuery = args.str("recipient_query")

            if (!directNumber.isNullOrBlank()) {
                val label = resolvedName ?: directNumber
                return ToolPreparationResult(
                    readyToConfirmOrExecute = true,
                    resolvedArgs = buildJsonObject {
                        put("platform", platform)
                        put("action", action)
                        put("phone_number", directNumber)
                        if (resolvedName != null) put("resolved_name", resolvedName)
                        put("message", message)
                    },
                    confirmationSummary = "WhatsApp to $label ($directNumber): \"$message\"",
                    readBackPrompt = "Prepare WhatsApp message to $label saying: $message. Should I proceed? Say yes or tap Confirm."
                )
            }

            if (!recipientQuery.isNullOrBlank()) {
                return when (val lookup = contactsLookup.resolvePhoneContact(recipientQuery)) {
                    is ContactResolutionResult.PermissionMissing -> ToolPreparationResult(
                        readyToConfirmOrExecute = false,
                        resolvedArgs = args,
                        failureMessage = "Contacts permission is not granted. Grant Contacts or provide a phone number for WhatsApp."
                    )
                    is ContactResolutionResult.NotFound -> ToolPreparationResult(
                        readyToConfirmOrExecute = false,
                        resolvedArgs = args,
                        failureMessage = "No contact found matching $recipientQuery."
                    )
                    is ContactResolutionResult.SingleMatch -> {
                        val match = lookup.match
                        ToolPreparationResult(
                            readyToConfirmOrExecute = true,
                            resolvedArgs = buildJsonObject {
                                put("platform", platform)
                                put("action", action)
                                put("phone_number", match.phoneNumber)
                                put("resolved_name", match.displayName)
                                put("message", message)
                            },
                            confirmationSummary = "WhatsApp to ${match.displayName} (${match.phoneNumber}): \"$message\"",
                            readBackPrompt = "Prepare WhatsApp message to ${match.displayName} saying: $message. Should I proceed? Say yes or tap Confirm."
                        )
                    }
                    is ContactResolutionResult.MultipleMatches -> ToolPreparationResult(
                        readyToConfirmOrExecute = false,
                        resolvedArgs = args,
                        confirmationSummary = "Multiple contacts match \"$recipientQuery\" for WhatsApp:",
                        readBackPrompt = "I found ${lookup.matches.size} contacts matching $recipientQuery. Tap who to message.",
                        candidates = lookup.matches.mapIndexed { idx, match ->
                            ToolCandidate(
                                id = "wa_${idx}_${match.phoneNumber}",
                                displayTitle = match.displayName,
                                subtitle = "${match.phoneTypeLabel}: ${match.phoneNumber}",
                                patchedArgs = buildJsonObject {
                                    put("platform", platform)
                                    put("action", action)
                                    put("phone_number", match.phoneNumber)
                                    put("resolved_name", match.displayName)
                                    put("message", message)
                                }
                            )
                        }
                    )
                }
            }
        }

        val platformLabel = platform.replaceFirstChar { it.uppercase() }
        val actionDesc = if (action == "create_post") "$platformLabel post draft" else "$platformLabel draft"
        return ToolPreparationResult(
            readyToConfirmOrExecute = true,
            resolvedArgs = buildJsonObject {
                put("platform", platform)
                put("action", action)
                args.str("recipient_query")?.let { put("recipient_query", it) }
                put("message", message)
            },
            confirmationSummary = "$actionDesc: \"$message\"",
            readBackPrompt = "Open $actionDesc saying: $message. Should I proceed? Say yes or tap Confirm."
        )
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val platform = args.str("platform")?.lowercase().orEmpty()
        val action = args.str("action")?.lowercase() ?: "send_message"
        val message = args.str("message").orEmpty()
        val phoneNumber = args.str("phone_number")
        val label = args.str("resolved_name") ?: phoneNumber ?: args.str("recipient_query")

        return when (platform) {
            "whatsapp" -> executeWhatsApp(action, phoneNumber, label, message)
            "instagram" -> executeShareDraft("Instagram", listOf("com.instagram.android"), message)
            "facebook" -> {
                val pkgs = if (action == "send_message") {
                    listOf("com.facebook.orca", "com.facebook.katana")
                } else {
                    listOf("com.facebook.katana", "com.facebook.orca")
                }
                executeShareDraft("Facebook", pkgs, message)
            }
            else -> ToolExecutionResult(false, """{"success":false,"error":"Unsupported platform"}""", "Unsupported social platform.")
        }
    }

    private suspend fun executeWhatsApp(
        action: String,
        phoneNumber: String?,
        label: String?,
        message: String
    ): ToolExecutionResult {
        val waPackage = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { isPackageInstalled(it) }
            ?: return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"WhatsApp is not installed"}""",
                spokenSummary = "WhatsApp is not installed on this device."
            )

        return try {
            val launchOutcome = if (!phoneNumber.isNullOrBlank()) {
                val digits = phoneNumber.replace(Regex("[^0-9+]"), "").removePrefix("+")
                val uri = Uri.parse("https://wa.me/$digits?text=${Uri.encode(message)}")
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    setPackage(waPackage)
                }
                ActivityLaunchHelper.launch(context, "WhatsApp message to ${label ?: "contact"}", waPackage, intent, 4217)
            } else {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, message)
                    setPackage(waPackage)
                }
                ActivityLaunchHelper.launch(context, "WhatsApp draft", waPackage, intent, 4217)
            }
            if (!launchOutcome.succeeded) {
                return launchOutcome.toToolResult(mapOf("platform" to "whatsapp"))
            }

            // Optional hands-free Send tap ONLY if user explicitly allowlisted WhatsApp AND Accessibility is active
            var sentViaAccessibility = false
            val allowlist = settingsRepository.settings.first().screenControlAllowlist
            if (action == "send_message" &&
                !phoneNumber.isNullOrBlank() &&
                ScreenControlPolicy.isAutomationPermitted(waPackage, allowlist) &&
                screenEngine.isAccessibilityConnected.value
            ) {
                val snapshot = screenEngine.awaitWindowTransition(expectedPackage = waPackage, timeoutMs = 1_500L)
                if (snapshot == null || !snapshot.sensitiveDetection.isSensitive) {
                    val clickOutcome = screenEngine.executeStep(
                        action = ScreenActionType.CLICK_NODE,
                        target = "Send",
                        expectedPackage = waPackage,
                        selector = SemanticSelector(query = "Send", clickableOnly = true)
                    )
                    sentViaAccessibility = clickOutcome.success
                }
            }

            val summary = if (sentViaAccessibility) {
                "Sent WhatsApp message to ${label ?: "contact"}."
            } else {
                "Opened WhatsApp draft${label?.let { " for $it" } ?: ""}. Tap Send in WhatsApp to finish."
            }
            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("platform", "whatsapp")
                    put("package", waPackage)
                    put("sentViaAccessibility", sentViaAccessibility)
                    label?.let { put("recipient", it) }
                }.toString(),
                spokenSummary = summary
            )
        } catch (t: Throwable) {
            SafeLog.e(TAG, "WhatsApp launch failed", t)
            ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "WhatsApp launch failed")
                }.toString(),
                spokenSummary = "Failed to open WhatsApp draft."
            )
        }
    }

    private fun executeShareDraft(
        platformLabel: String,
        candidatePackages: List<String>,
        message: String
    ): ToolExecutionResult {
        val targetPkg = candidatePackages.firstOrNull { isPackageInstalled(it) }
            ?: return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"$platformLabel is not installed"}""",
                spokenSummary = "$platformLabel is not installed on this device."
            )

        return try {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, message)
                setPackage(targetPkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val canHandleShare = shareIntent.resolveActivity(context.packageManager) != null
            val targetIntent = if (canHandleShare) {
                shareIntent
            } else {
                context.packageManager.getLaunchIntentForPackage(targetPkg)
                    ?: error("No launch intent for $targetPkg")
            }
            val outcome = ActivityLaunchHelper.launch(
                context = context,
                label = "$platformLabel draft",
                packageName = targetPkg,
                intent = targetIntent,
                notificationId = 4218
            )
            if (outcome.succeeded) {
                ToolExecutionResult(
                    success = true,
                    outputJson = buildJsonObject {
                        put("success", true)
                        put("status", outcome.status.name)
                        put("platform", platformLabel.lowercase())
                        put("package", targetPkg)
                        put("draftOpened", true)
                    }.toString(),
                    spokenSummary = "Opened $platformLabel draft with your text. Review and tap post or send."
                )
            } else {
                outcome.toToolResult(mapOf("platform" to platformLabel.lowercase(), "package" to targetPkg))
            }
        } catch (t: Throwable) {
            SafeLog.e(TAG, "$platformLabel draft failed", t)
            ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "$platformLabel draft failed")
                }.toString(),
                spokenSummary = "Could not open $platformLabel draft."
            )
        }
    }

    private fun isPackageInstalled(packageName: String): Boolean =
        runCatching {
            context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            true
        }.getOrDefault(false)

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    companion object {
        private const val TAG = "SocialMessageTool"
    }
}
