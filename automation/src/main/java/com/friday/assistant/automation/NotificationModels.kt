package com.friday.assistant.automation

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.service.notification.StatusBarNotification
import com.friday.assistant.core.logging.SecretRedactor
import com.friday.assistant.core.safety.UntrustedData
import com.friday.assistant.core.safety.UntrustedSource
import com.friday.assistant.core.safety.UntrustedText

data class NotificationReplyTarget(
    val key: String,
    val actionTitle: String,
    val remoteInputResultKey: String,
    val remoteInput: RemoteInput,
    val pendingIntent: PendingIntent
)

data class CapturedNotification(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val postTimeMs: Long,
    val title: UntrustedData,
    val text: UntrustedData,
    val category: String?,
    val hasDirectReply: Boolean,
    val replyActionLabel: String?
) {
    fun formatForContext(): String {
        val replyTag = if (hasDirectReply) " [DirectReply:${replyActionLabel ?: "Reply"}]" else ""
        return "App=$appLabel ($packageName)$replyTag | Title=${title.content.safeContent} | Body=${text.content.safeContent}"
    }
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
        replyActionLabel: String? = null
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
            replyActionLabel = replyActionLabel
        )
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
        val rawTitle = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val rawBigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val rawBody = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val rawSub = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        val body = listOf(rawBigText, rawBody, rawSub).firstOrNull { it.isNotBlank() }.orEmpty()

        // Skip empty ongoing system banners with no reply action
        var replyTarget: NotificationReplyTarget? = null
        val actions = notification.actions
        if (actions != null) {
            for (action in actions) {
                val remoteInput = action.remoteInputs?.firstOrNull()
                val pi = action.actionIntent
                if (remoteInput != null && pi != null && !remoteInput.resultKey.isNullOrBlank()) {
                    replyTarget = NotificationReplyTarget(
                        key = sbn.key,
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

        val captured = buildCaptured(
            key = sbn.key,
            packageName = sbn.packageName,
            appLabel = appLabel,
            postTimeMs = sbn.postTime,
            rawTitle = rawTitle,
            rawText = body,
            category = notification.category,
            hasDirectReply = replyTarget != null,
            replyActionLabel = replyTarget?.actionTitle
        )
        return captured to replyTarget
    }
}
