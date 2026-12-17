package com.friday.assistant.automation

import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.core.safety.UntrustedData
import com.friday.assistant.core.safety.UntrustedSource
import com.friday.assistant.core.safety.UntrustedText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

internal object NoOpAutomationAuditLogger : AuditLogger {
    override suspend fun log(event: AuditEvent) = Unit
    override fun observeRecent(limit: Int): Flow<List<AuditEvent>> = MutableStateFlow(emptyList())
    override suspend fun clearAll() = Unit
}

@Singleton
class NotificationStore @Inject constructor(
    private val auditLogger: AuditLogger
) {
    constructor() : this(NoOpAutomationAuditLogger)

    private val lock = Any()
    private val notificationsMap = LinkedHashMap<String, CapturedNotification>()
    private val replyTargets = ConcurrentHashMap<String, NotificationReplyTarget>()

    private val _notifications = MutableStateFlow<List<CapturedNotification>>(emptyList())
    val notifications: StateFlow<List<CapturedNotification>> = _notifications.asStateFlow()

    private val _isListenerConnected = MutableStateFlow(false)
    val isListenerConnected: StateFlow<Boolean> = _isListenerConnected.asStateFlow()

    fun setListenerConnected(connected: Boolean) {
        _isListenerConnected.value = connected
        if (!connected) {
            synchronized(lock) {
                notificationsMap.clear()
                replyTargets.clear()
                _notifications.value = emptyList()
            }
        }
    }

    fun onNotificationPosted(
        captured: CapturedNotification,
        replyTarget: NotificationReplyTarget? = null
    ) {
        synchronized(lock) {
            notificationsMap.remove(captured.key)
            notificationsMap[captured.key] = captured
            if (replyTarget != null) {
                replyTargets[captured.key] = replyTarget
            } else {
                replyTargets.remove(captured.key)
            }
            trimLocked()
            emitSnapshotLocked()
        }
    }

    fun onNotificationRemoved(key: String) {
        synchronized(lock) {
            notificationsMap.remove(key)
            replyTargets.remove(key)
            emitSnapshotLocked()
        }
    }

    fun replaceAllActive(items: List<Pair<CapturedNotification, NotificationReplyTarget?>>) {
        synchronized(lock) {
            notificationsMap.clear()
            replyTargets.clear()
            items.sortedBy { it.first.postTimeMs }.forEach { (captured, target) ->
                notificationsMap[captured.key] = captured
                if (target != null) {
                    replyTargets[captured.key] = target
                }
            }
            trimLocked()
            emitSnapshotLocked()
        }
    }

    fun getRecent(appOrPackageFilter: String? = null, limit: Int = 10): List<CapturedNotification> {
        val norm = appOrPackageFilter?.trim()?.lowercase().orEmpty()
        return _notifications.value
            .let { list ->
                if (norm.isBlank()) list
                else list.filter {
                    it.appLabel.lowercase().contains(norm) ||
                        it.packageName.lowercase().contains(norm) ||
                        it.title.content.safeContent.lowercase().contains(norm)
                }
            }
            .take(limit.coerceIn(1, MAX_NOTIFICATIONS))
    }

    fun buildUntrustedSummaryData(items: List<CapturedNotification>): UntrustedData {
        val body = if (items.isEmpty()) {
            "No matching notifications."
        } else {
            items.joinToString("\n") { "- ${it.formatForContext()}" }
        }
        return UntrustedText.wrap(UntrustedSource.NOTIFICATION, body)
    }

    fun findReplyable(query: String?): List<CapturedNotification> {
        val replyable = _notifications.value.filter { it.hasDirectReply && replyTargets.containsKey(it.key) }
        val q = query?.trim()?.lowercase().orEmpty()
        if (q.isBlank() || q == "latest" || q == "last" || q == "recent") {
            return replyable
        }
        val filtered = replyable.filter { item ->
            item.appLabel.lowercase().contains(q) ||
                item.packageName.lowercase().contains(q) ||
                item.title.content.safeContent.lowercase().contains(q) ||
                item.text.content.safeContent.lowercase().contains(q)
        }
        return filtered.ifEmpty { emptyList() }
    }

    fun getNotificationByKey(key: String): CapturedNotification? =
        _notifications.value.firstOrNull { it.key == key }

    suspend fun sendDirectReply(
        context: Context,
        key: String,
        replyText: String
    ): Result<String> {
        val cleanReply = replyText.trim()
        if (cleanReply.isEmpty()) {
            return Result.failure(IllegalArgumentException("Reply text cannot be empty"))
        }
        val target = replyTargets[key]
            ?: return Result.failure(IllegalStateException("Notification no longer supports Direct Reply or was dismissed"))
        val meta = getNotificationByKey(key)
        val recipientLabel = meta?.title?.content?.safeContent?.ifBlank { meta.appLabel } ?: "notification"

        return try {
            val fillInIntent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(target.remoteInputResultKey, cleanReply)
            }
            RemoteInput.addResultsToIntent(arrayOf(target.remoteInput), fillInIntent, bundle)
            target.pendingIntent.send(context, 0, fillInIntent)

            auditLogger?.log(
                AuditEvent(
                    category = "NOTIFICATION",
                    action = "DIRECT_REPLY",
                    summary = "Sent Direct Reply to ${meta?.appLabel ?: "app"} ($recipientLabel)",
                    riskLevel = RiskLevel.HIGH,
                    outcome = "SUCCESS"
                )
            )
            Result.success(recipientLabel)
        } catch (t: Throwable) {
            SafeLog.e(TAG, "Direct reply failed", t)
            auditLogger?.log(
                AuditEvent(
                    category = "NOTIFICATION",
                    action = "DIRECT_REPLY",
                    summary = "Direct Reply failed for $recipientLabel: ${t.message}",
                    riskLevel = RiskLevel.HIGH,
                    outcome = "FAILED"
                )
            )
            Result.failure(t)
        }
    }

    private fun trimLocked() {
        while (notificationsMap.size > MAX_NOTIFICATIONS) {
            val oldestKey = notificationsMap.entries.firstOrNull()?.key ?: break
            notificationsMap.remove(oldestKey)
            replyTargets.remove(oldestKey)
        }
    }

    private fun emitSnapshotLocked() {
        _notifications.value = notificationsMap.values.sortedByDescending { it.postTimeMs }
    }

    companion object {
        private const val TAG = "NotificationStore"
        private const val MAX_NOTIFICATIONS = 50
    }
}
