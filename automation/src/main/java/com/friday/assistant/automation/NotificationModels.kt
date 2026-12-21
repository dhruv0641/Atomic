package com.friday.assistant.automation

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.service.notification.StatusBarNotification
import com.friday.assistant.core.logging.SecretRedactor
import com.friday.assistant.core.safety.UntrustedData
import com.friday.assistant.core.safety.UntrustedSource
import com.friday.assistant.core.safety.UntrustedText

enum class NotificationPriority(val weight: Int) {
    CRITICAL(4),
    HIGH(3),
    NORMAL(2),
    LOW(1)
}

data class NotificationReplyTarget(
    val key: String,
    val postTimeMs: Long,
    val packageName: String,
    val recipientLabel: String,
    val actionTitle: String,
    val remoteInputResultKey: String,
    val remoteInput: RemoteInput,
    val pendingIntent: PendingIntent
) {
    constructor(
        key: String,
        actionTitle: String,
        remoteInputResultKey: String,
        remoteInput: RemoteInput,
        pendingIntent: PendingIntent
    ) : this(
        key = key,
        postTimeMs = 0L,
        packageName = "",
        recipientLabel = "",
        actionTitle = actionTitle,
        remoteInputResultKey = remoteInputResultKey,
        remoteInput = remoteInput,
        pendingIntent = pendingIntent
    )
}

data class CapturedNotification(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val postTimeMs: Long,
    val title: UntrustedData,
    val text: UntrustedData,
    val category: String?,
    val hasDirectReply: Boolean,
    val replyActionLabel: String?,
    val priority: NotificationPriority = NotificationPriority.NORMAL,
    val groupKey: String? = null,
    val isOngoing: Boolean = false
) {
    fun formatForContext(): String {
        val replyTag = if (hasDirectReply) " [DirectReply:${replyActionLabel ?: "Reply"}]" else ""
        val prioTag = if (priority == NotificationPriority.CRITICAL || priority == NotificationPriority.HIGH) {
            " [${priority.name}]"
        } else {
            ""
        }
        return "App=$appLabel ($packageName)$prioTag$replyTag | Title=${title.content.safeContent} | Body=${text.content.safeContent}"
    }
}

data class NotificationGroupSummary(
    val groupId: String,
    val packageName: String,
    val appLabel: String,
    val priority: NotificationPriority,
    val count: Int,
    val latestPostTimeMs: Long,
    val hasDirectReply: Boolean,
    val latestTitle: String,
    val latestText: String,
    val notifications: List<CapturedNotification>
)

data class DirectReplyReceipt(
    val key: String,
    val packageName: String,
    val recipientLabel: String,
    val postTimeMs: Long,
    val sentAtMs: Long,
    val messageLength: Int
)

interface NotificationHostBridge {
    fun dismissNotification(key: String): Boolean
    fun dismissAllDismissible(): Int
}

object NotificationExtractor {

    fun buildCaptured(
        key: String,
        packageName: String,
        appLabel: String,
        postTimeMs: Long,
        rawTitle: String,
        rawText: String,
        category: String? = null,
        hasDirectReply: Boolean = false,
        replyActionLabel: String? = null,
        priority: NotificationPriority = inferPriority(category, hasDirectReply, isOngoing = false, rawPriority = 0),
        groupKey: String? = null,
        isOngoing: Boolean = false
    ): CapturedNotification {
        val safeTitle = SecretRedactor.redact(rawTitle.trim()).take(300)
        val safeText = SecretRedactor.redact(rawText.trim()).take(1_500)
        return CapturedNotification(
            key = key,
            packageName = packageName,
            appLabel = appLabel.ifBlank { packageName },
            postTimeMs = postTimeMs,
            title = UntrustedText.wrap(UntrustedSource.NOTIFICATION, safeTitle),
            text = UntrustedText.wrap(UntrustedSource.NOTIFICATION, safeText),
            category = category,
            hasDirectReply = hasDirectReply,
            replyActionLabel = replyActionLabel,
            priority = priority,
            groupKey = groupKey ?: "$packageName|${safeTitle.lowercase().ifBlank { "general" }}",
            isOngoing = isOngoing
        )
    }

    fun inferPriority(
        category: String?,
        hasDirectReply: Boolean,
        isOngoing: Boolean,
        rawPriority: Int
    ): NotificationPriority {
        return when {
            category == Notification.CATEGORY_CALL || category == Notification.CATEGORY_ALARM ->
                NotificationPriority.CRITICAL
            hasDirectReply ||
                category == Notification.CATEGORY_MESSAGE ||
                category == Notification.CATEGORY_EVENT ||
                category == Notification.CATEGORY_REMINDER ||
                rawPriority >= 1 ->
                NotificationPriority.HIGH
            category == Notification.CATEGORY_PROMO ||
                category == Notification.CATEGORY_RECOMMENDATION ||
                isOngoing ||
                rawPriority <= -1 ->
                NotificationPriority.LOW
            else -> NotificationPriority.NORMAL
        }
    }

    fun extract(
        sbn: StatusBarNotification,
        appLabel: String,
        selfPackageName: String
    ): Pair<CapturedNotification, NotificationReplyTarget?>? {
        if (sbn.packageName == selfPackageName) return null
        val notification = sbn.notification ?: return null
        val flags = notification.flags
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return null

        val extras = notification.extras
        val rawTitle = extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?.takeIf { it.isNotBlank() }
            ?: extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val rawBigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val rawBody = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val rawSub = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        val body = listOf(rawBigText, rawBody, rawSub).firstOrNull { it.isNotBlank() }.orEmpty()

        var replyTarget: NotificationReplyTarget? = null
        val actions = notification.actions
        if (actions != null) {
            for (action in actions) {
                val remoteInput = action.remoteInputs?.firstOrNull()
                val pi = action.actionIntent
                if (remoteInput != null && pi != null && !remoteInput.resultKey.isNullOrBlank()) {
                    replyTarget = NotificationReplyTarget(
                        key = sbn.key,
                        postTimeMs = sbn.postTime,
                        packageName = sbn.packageName,
                        recipientLabel = SecretRedactor.redact(rawTitle.trim()).ifBlank { appLabel },
                        actionTitle = action.title?.toString().orEmpty().ifBlank { "Reply" },
                        remoteInputResultKey = remoteInput.resultKey,
                        remoteInput = remoteInput,
                        pendingIntent = pi
                    )
                    break
                }
            }
        }

        val isOngoing = (flags and Notification.FLAG_ONGOING_EVENT) != 0
        if (isOngoing && replyTarget == null && rawTitle.isBlank() && body.isBlank()) {
            return null
        }
        if (rawTitle.isBlank() && body.isBlank() && replyTarget == null) {
            return null
        }

        @Suppress("DEPRECATION")
        val rawPriority = notification.priority
        val computedPriority = inferPriority(
            category = notification.category,
            hasDirectReply = replyTarget != null,
            isOngoing = isOngoing,
            rawPriority = rawPriority
        )

        val captured = buildCaptured(
            key = sbn.key,
            packageName = sbn.packageName,
            appLabel = appLabel,
            postTimeMs = sbn.postTime,
            rawTitle = rawTitle,
            rawText = body,
            category = notification.category,
            hasDirectReply = replyTarget != null,
            replyActionLabel = replyTarget?.actionTitle,
            priority = computedPriority,
            groupKey = sbn.groupKey,
            isOngoing = isOngoing
        )
        return captured to replyTarget
    }
}
