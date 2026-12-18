package com.friday.assistant.tools.core

import com.friday.assistant.automation.NotificationStore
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DismissNotificationTool @Inject constructor(
    private val notificationStore: NotificationStore
) : FridayTool {

    override val name: String = "dismiss_notification"
    override val description: String =
        "Dismiss one notification or clear notifications matching an app/sender. Ongoing system notifications are never dismissed."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "notification_key" to stringProp("Exact notification key to dismiss"),
            "query" to stringProp("App name, sender filter, or 'all' to clear dismissible notifications")
        )
    )
    override val riskLevel: RiskLevel = RiskLevel.LOW
    override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 5_000L

    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
        if (!notificationStore.isListenerConnected.value) {
            return ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "Notification Access is not enabled. Enable Friday in Notification Access settings first."
            )
        }
        val key = args.str("notification_key")
        if (!key.isNullOrBlank()) {
            val item = notificationStore.getNotificationByKey(key)
                ?: return ToolPreparationResult(false, args, failureMessage = "That notification is no longer active.")
            if (item.isOngoing) {
                return ToolPreparationResult(false, args, failureMessage = "Ongoing system notifications cannot be dismissed.")
            }
            return ToolPreparationResult(readyToConfirmOrExecute = true, resolvedArgs = args)
        }

        val query = args.str("query")
        if (query.equals("all", ignoreCase = true)) {
            val count = notificationStore.notifications.value.count { !it.isOngoing }
            if (count == 0) {
                return ToolPreparationResult(false, args, failureMessage = "You have no dismissible notifications.")
            }
            return ToolPreparationResult(
                readyToConfirmOrExecute = true,
                resolvedArgs = buildJsonObject { put("query", "all") },
                confirmationSummary = "Dismiss all $count notifications",
                readBackPrompt = "Should I dismiss all $count notifications? Say yes or tap Confirm.",
                forceConfirmation = true
            )
        }

        val matches = notificationStore.getRecent(query, 10).filter { !it.isOngoing }
        return when {
            matches.isEmpty() -> ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = if (query.isNullOrBlank()) "No dismissible notifications found." else "No dismissible notifications matching '$query'."
            )
            matches.size == 1 -> ToolPreparationResult(
                readyToConfirmOrExecute = true,
                resolvedArgs = buildJsonObject { put("notification_key", matches.first().key) }
            )
            !query.isNullOrBlank() -> ToolPreparationResult(
                readyToConfirmOrExecute = true,
                resolvedArgs = args,
                confirmationSummary = "Dismiss ${matches.size} notifications matching '$query'",
                readBackPrompt = "Dismiss ${matches.size} notifications from $query? Say yes or tap Confirm.",
                forceConfirmation = true
            )
            else -> ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                confirmationSummary = "Select which notification to dismiss:",
                readBackPrompt = "I found ${matches.size} notifications. Tap which one to dismiss.",
                candidates = matches.take(5).mapIndexed { idx, item ->
                    val label = item.title.content.safeContent.ifBlank { item.appLabel }
                    ToolCandidate(
                        id = "dismiss_notif_$idx",
                        displayTitle = "$label (${item.appLabel})",
                        subtitle = item.text.content.safeContent.take(80),
                        patchedArgs = buildJsonObject { put("notification_key", item.key) }
                    )
                }
            )
        }
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val key = args.str("notification_key")
        if (!key.isNullOrBlank()) {
            return notificationStore.dismissNotification(key).fold(
                onSuccess = { label ->
                    ToolExecutionResult(
                        success = true,
                        outputJson = buildJsonObject {
                            put("success", true)
                            put("dismissedKey", key)
                            put("label", label)
                        }.toString(),
                        spokenSummary = "Dismissed notification from $label."
                    )
                },
                onFailure = { err ->
                    ToolExecutionResult(
                        success = false,
                        outputJson = """{"success":false,"error":"${err.message ?: "Dismiss failed"}"}""",
                        spokenSummary = err.message ?: "Could not dismiss notification."
                    )
                }
            )
        }

        val query = args.str("query")
        return notificationStore.dismissMatching(query).fold(
            onSuccess = { count ->
                ToolExecutionResult(
                    success = count > 0,
                    outputJson = buildJsonObject {
                        put("success", count > 0)
                        put("dismissedCount", count)
                    }.toString(),
                    spokenSummary = if (count > 0) {
                        "Dismissed $count notification${if (count == 1) "" else "s"}."
                    } else {
                        "No notifications were dismissed."
                    }
                )
            },
            onFailure = { err ->
                ToolExecutionResult(
                    success = false,
                    outputJson = """{"success":false,"error":"${err.message ?: "Dismiss failed"}"}""",
                    spokenSummary = err.message ?: "Could not dismiss notifications."
                )
            }
        )
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}
