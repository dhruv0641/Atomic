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
    private val replyReceipts = ArrayDeque<DirectReplyReceipt>()

    @Volatile
    private var hostBridge: NotificationHostBridge? = null

    private val _notifications = MutableStateFlow<List<CapturedNotification>>(emptyList())
    val notifications: StateFlow<List<CapturedNotification>> = _notifications.asStateFlow()

    private val _isListenerConnected = MutableStateFlow(false)
    val isListenerConnected: StateFlow<Boolean> = _isListenerConnected.asStateFlow()

    fun attachHostBridge(bridge: NotificationHostBridge) {
        hostBridge = bridge
    }

    fun detachHostBridge() {
        hostBridge = null
    }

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
                        it.title.content.safeContent.lowercase().contains(norm) ||
                        it.text.content.safeContent.lowercase().contains(norm)
                }
            }
            .take(limit.coerceIn(1, MAX_NOTIFICATIONS))
    }

    fun getPrioritized(
        appOrPackageFilter: String? = null,
        limit: Int = 10,
        minPriority: NotificationPriority = NotificationPriority.LOW
    ): List<CapturedNotification> {
        val norm = appOrPackageFilter?.trim()?.lowercase().orEmpty()
        return _notifications.value
            .asSequence()
            .filter { it.priority.weight >= minPriority.weight }
            .filter {
                norm.isBlank() ||
                    it.appLabel.lowercase().contains(norm) ||
                    it.packageName.lowercase().contains(norm) ||
                    it.title.content.safeContent.lowercase().contains(norm) ||
                    it.text.content.safeContent.lowercase().contains(norm)
            }
            .sortedWith(
                compareByDescending<CapturedNotification> { it.priority.weight }
                    .thenByDescending { it.postTimeMs }
            )
            .take(limit.coerceIn(1, MAX_NOTIFICATIONS))
            .toList()
    }

    fun getGroupedSummaries(
        appOrPackageFilter: String? = null,
        limit: Int = 10
    ): List<NotificationGroupSummary> {
        val filtered = getPrioritized(appOrPackageFilter, MAX_NOTIFICATIONS, NotificationPriority.LOW)
        return filtered
            .groupBy { item ->
                val titlePart = item.title.content.safeContent.trim().lowercase().ifBlank { "general" }
                item.groupKey?.takeIf { it.isNotBlank() } ?: "${item.packageName}|$titlePart"
            }
            .entries
            .map { (groupId, items) ->
                val ordered = items.sortedByDescending { it.postTimeMs }
                val latest = ordered.first()
                val highestPriority = ordered.maxByOrNull { it.priority.weight }?.priority
                    ?: NotificationPriority.NORMAL
                NotificationGroupSummary(
                    groupId = groupId,
                    packageName = latest.packageName,
                    appLabel = latest.appLabel,
                    priority = highestPriority,
                    count = ordered.size,
                    latestPostTimeMs = latest.postTimeMs,
                    hasDirectReply = ordered.any { it.hasDirectReply },
                    latestTitle = latest.title.content.safeContent,
                    latestText = latest.text.content.safeContent,
                    notifications = ordered
                )
            }
            .sortedWith(
                compareByDescending<NotificationGroupSummary> { it.priority.weight }
                    .thenByDescending { it.latestPostTimeMs }
            )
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

    fun buildUntrustedGroupedSummaryData(groups: List<NotificationGroupSummary>): UntrustedData {
        val body = if (groups.isEmpty()) {
            "No matching notification groups."
        } else {
            groups.joinToString("\n") { g ->
                val countNote = if (g.count > 1) " (${g.count} items)" else ""
                "- [${g.priority.name}] ${g.appLabel}$countNote | Title=${g.latestTitle} | Latest=${g.latestText}"
            }
        }
        return UntrustedText.wrap(UntrustedSource.NOTIFICATION, body)
    }

    fun findReplyable(query: String?): List<CapturedNotification> {
        val replyable = _notifications.value
            .filter { it.hasDirectReply && replyTargets.containsKey(it.key) }
            .sortedWith(
                compareByDescending<CapturedNotification> { it.priority.weight }
                    .thenByDescending { it.postTimeMs }
            )
        val q = query?.trim()?.lowercase().orEmpty()
        if (q.isBlank() || q == "latest" || q == "last" || q == "recent") {
            return replyable
        }
        return replyable.filter { item ->
            item.appLabel.lowercase().contains(q) ||
                item.packageName.lowercase().contains(q) ||
                item.title.content.safeContent.lowercase().contains(q) ||
                item.text.content.safeContent.lowercase().contains(q)
        }
    }

    fun getNotificationByKey(key: String): CapturedNotification? =
        _notifications.value.firstOrNull { it.key == key }

    fun getReplyReceiptForKey(key: String, minSentAtMs: Long = 0L): DirectReplyReceipt? =
        synchronized(lock) {
            replyReceipts.lastOrNull { it.key == key && it.sentAtMs >= minSentAtMs }
        }

    suspend fun dismissNotification(key: String): Result<String> {
        val item = getNotificationByKey(key)
            ?: return Result.failure(IllegalStateException("Notification is no longer active."))
        if (item.isOngoing) {
            return Result.failure(IllegalStateException("Ongoing system notifications cannot be dismissed automatically."))
        }
        val bridge = hostBridge
            ?: return Result.failure(IllegalStateException("Notification listener bridge is not connected."))
        val ok = runCatching { bridge.dismissNotification(key) }.getOrDefault(false)
        if (!ok) {
            return Result.failure(IllegalStateException("Notification could not be dismissed."))
        }
        onNotificationRemoved(key)
        val label = item.title.content.safeContent.ifBlank { item.appLabel }
        auditLogger.log(
            AuditEvent(
                category = "NOTIFICATION",
                action = "DISMISS",
                summary = "Dismissed notification from ${item.appLabel} ($label)",
                riskLevel = RiskLevel.LOW,
                outcome = "SUCCESS"
            )
        )
        return Result.success(label)
    }

    suspend fun dismissMatching(query: String?): Result<Int> {
        val bridge = hostBridge
            ?: return Result.failure(IllegalStateException("Notification listener bridge is not connected."))
        val norm = query?.trim()?.lowercase().orEmpty()
        val targets = if (norm.isBlank() || norm == "all") {
            _notifications.value.filter { !it.isOngoing }
        } else {
            _notifications.value.filter { item ->
                !item.isOngoing && (
                    item.appLabel.lowercase().contains(norm) ||
                        item.packageName.lowercase().contains(norm) ||
                        item.title.content.safeContent.lowercase().contains(norm)
                    )
            }
        }
        if (targets.isEmpty()) return Result.success(0)
        var dismissed = 0
        for (item in targets) {
            if (runCatching { bridge.dismissNotification(item.key) }.getOrDefault(false)) {
                onNotificationRemoved(item.key)
                dismissed++
            }
        }
        auditLogger.log(
            AuditEvent(
                category = "NOTIFICATION",
                action = "DISMISS_BATCH",
                summary = "Dismissed $dismissed notification(s) matching '${query ?: "all"}'",
                riskLevel = RiskLevel.LOW,
                outcome = if (dismissed > 0) "SUCCESS" else "FAILED"
            )
        )
        return Result.success(dismissed)
    }

    suspend fun sendDirectReply(
        context: Context,
        key: String,
        replyText: String,
        expectedPostTimeMs: Long? = null
    ): Result<String> {
        val cleanReply = replyText.trim()
        if (cleanReply.isEmpty()) {
            return Result.failure(IllegalArgumentException("Reply text cannot be empty"))
        }
        val target = replyTargets[key]
            ?: return Result.failure(IllegalStateException("Notification no longer supports Direct Reply or was dismissed"))
        val meta = getNotificationByKey(key)
            ?: return Result.failure(IllegalStateException("Notification is no longer active"))

        if (expectedPostTimeMs != null && expectedPostTimeMs > 0L && meta.postTimeMs != expectedPostTimeMs) {
            return Result.failure(
                IllegalStateException("Notification changed after confirmation; aborted reply to prevent wrong-recipient send.")
            )
        }

        val recipientLabel = meta.title.content.safeContent.ifBlank { meta.appLabel }

        return try {
            val fillInIntent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(target.remoteInputResultKey, cleanReply)
            }
            RemoteInput.addResultsToIntent(arrayOf(target.remoteInput), fillInIntent, bundle)
            target.pendingIntent.send(context, 0, fillInIntent)

            synchronized(lock) {
                if (replyReceipts.size >= MAX_REPLY_RECEIPTS) {
                    replyReceipts.removeFirst()
                }
                replyReceipts.addLast(
                    DirectReplyReceipt(
                        key = key,
                        packageName = meta.packageName,
                        recipientLabel = recipientLabel,
                        postTimeMs = meta.postTimeMs,
                        sentAtMs = System.currentTimeMillis(),
                        messageLength = cleanReply.length
                    )
                )
            }

            auditLogger.log(
                AuditEvent(
                    category = "NOTIFICATION",
                    action = "DIRECT_REPLY",
                    summary = "Sent Direct Reply to ${meta.appLabel} ($recipientLabel) [key=$key]",
                    riskLevel = RiskLevel.HIGH,
                    outcome = "SUCCESS"
                )
            )
            Result.success(recipientLabel)
        } catch (t: Throwable) {
            SafeLog.e(TAG, "Direct reply failed", t)
            auditLogger.log(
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
        private const val MAX_REPLY_RECEIPTS = 25
    }
}
