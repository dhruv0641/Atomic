package com.friday.assistant.tools.core

import android.content.Context
import com.friday.assistant.automation.NotificationStore
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolCandidate
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolPreparationResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.intProp
import com.friday.assistant.tools.long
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
class ReplyNotificationTool @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val notificationStore: NotificationStore
) : FridayTool {

    override val name: String = "reply_notification"
    override val description: String =
        "Send a Direct Reply to an active notification using Android RemoteInput. Always requires user confirmation after read-back."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "notification_key" to stringProp("Exact notification key if already selected"),
            "expected_post_time_ms" to intProp("Notification postTimeMs bound at confirmation to prevent TOCTOU target drift"),
            "query" to stringProp("App name or sender name to reply to"),
            "message" to stringProp("Reply body text")
        ),
        required = listOf("message")
    )
    override val riskLevel: RiskLevel = RiskLevel.HIGH
    override val actionCategory: ActionCategory = ActionCategory.SEND_MESSAGE
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 10_000L

    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
        val message = (args.str("message") ?: args.str("reply_text"))
            ?: return ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "What reply message should I send?"
            )
        if (!notificationStore.isListenerConnected.value) {
            return ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "Notification Access is not enabled. Enable Friday in Notification Access settings first."
            )
        }

        val explicitKey = args.str("notification_key")
        if (!explicitKey.isNullOrBlank()) {
            val item = notificationStore.getNotificationByKey(explicitKey)
                ?: return ToolPreparationResult(
                    readyToConfirmOrExecute = false,
                    resolvedArgs = args,
                    failureMessage = "That notification is no longer active."
                )
            val label = item.title.content.safeContent.ifBlank { item.appLabel }
            return ToolPreparationResult(
                readyToConfirmOrExecute = true,
                resolvedArgs = buildJsonObject {
                    put("notification_key", explicitKey)
                    put("expected_post_time_ms", item.postTimeMs)
                    put("message", message)
                },
                confirmationSummary = "Reply to ${item.appLabel} ($label): \"$message\"",
                readBackPrompt = "Reply to $label on ${item.appLabel} saying: $message. Should I send it? Say yes or tap Confirm."
            )
        }

        val query = args.str("query")
        val matches = notificationStore.findReplyable(query)
        return when {
            matches.isEmpty() -> ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = if (query.isNullOrBlank()) {
                    "No active notifications support Direct Reply."
                } else {
                    "No replyable notification found matching $query."
                }
            )
            matches.size == 1 -> {
                val item = matches.first()
                val label = item.title.content.safeContent.ifBlank { item.appLabel }
                ToolPreparationResult(
                    readyToConfirmOrExecute = true,
                    resolvedArgs = buildJsonObject {
                        put("notification_key", item.key)
                        put("expected_post_time_ms", item.postTimeMs)
                        put("message", message)
                    },
                    confirmationSummary = "Reply to ${item.appLabel} ($label): \"$message\"",
                    readBackPrompt = "Reply to $label on ${item.appLabel} saying: $message. Should I send it? Say yes or tap Confirm."
                )
            }
            else -> ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                confirmationSummary = "Multiple replyable notifications found. Tap which one to reply to:",
                readBackPrompt = "I found ${matches.size} replyable notifications. Please tap which one to reply to.",
                candidates = matches.take(5).mapIndexed { idx, item ->
                    val label = item.title.content.safeContent.ifBlank { item.appLabel }
                    ToolCandidate(
                        id = "notif_reply_$idx",
                        displayTitle = "$label (${item.appLabel})",
                        subtitle = item.text.content.safeContent.take(80),
                        patchedArgs = buildJsonObject {
                            put("notification_key", item.key)
                            put("expected_post_time_ms", item.postTimeMs)
                            put("message", message)
                        }
                    )
                }
            )
        }
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val key = args.str("notification_key")
            ?: return ToolExecutionResult(false, """{"success":false,"error":"Missing notification_key"}""", "Missing notification key.")
        val message = (args.str("message") ?: args.str("reply_text"))
            ?: return ToolExecutionResult(false, """{"success":false,"error":"Missing message"}""", "Reply message is empty.")
        val expectedPostTimeMs = args.long("expected_post_time_ms")

        val res = notificationStore.sendDirectReply(
            context = context,
            key = key,
            replyText = message,
            expectedPostTimeMs = expectedPostTimeMs
        )
        return res.fold(
            onSuccess = { label ->
                val receipt = notificationStore.getReplyReceiptForKey(key)
                ToolExecutionResult(
                    success = true,
                    outputJson = buildJsonObject {
                        put("success", true)
                        put("recipient", label)
                        put("notificationKey", key)
                        put("remoteInputSent", true)
                        if (receipt != null) {
                            put("postTimeMs", receipt.postTimeMs)
                            put("sentAtMs", receipt.sentAtMs)
                        }
                    }.toString(),
                    spokenSummary = "Sent reply to $label."
                )
            },
            onFailure = { err ->
                ToolExecutionResult(
                    success = false,
                    outputJson = buildJsonObject {
                        put("success", false)
                        put("error", err.message ?: "Direct reply failed")
                    }.toString(),
                    spokenSummary = err.message ?: "Could not send notification reply."
                )
            }
        )
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}
