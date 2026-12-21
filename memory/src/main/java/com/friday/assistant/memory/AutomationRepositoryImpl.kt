package com.friday.assistant.memory

import androidx.room.withTransaction
import com.friday.assistant.core.automation.*
import com.friday.assistant.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AutomationRepositoryImpl @Inject constructor(
    private val database: FridayDatabase,
    private val dao: AutomationDao,
    private val settings: SettingsRepository
) : AutomationStore {
    private val mutex = Mutex()
    private val json = Json { encodeDefaults = true }
    private val occurrence = Regex("[A-Za-z0-9_.:-]{1,128}")
    private val reason = Regex("[A-Z0-9_]{1,80}")

    override fun observeRules(): Flow<List<AutomationRule>> =
        dao.observeRules().map { rows -> rows.mapNotNull(::decode) }

    override suspend fun getRule(id: String): AutomationRule? = withContext(Dispatchers.IO) {
        dao.findRule(id)?.let(::decode)
    }

    override suspend fun saveDraft(rule: AutomationRule, expectedRevision: Long?): AutomationWriteResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                settings.withPrivacyWrite { current ->
                    if (current.privateMode) return@withPrivacyWrite AutomationWriteResult.Rejected("Private Mode blocks automation changes.")
                    val errors = AutomationRulePolicy.validate(rule)
                    if (errors.isNotEmpty()) return@withPrivacyWrite AutomationWriteResult.Rejected(errors.first())
                    database.withTransaction {
                        val previous = dao.findRule(rule.id)
                        if (previous == null && (expectedRevision != null || rule.instanceId.isNotEmpty()))
                            return@withTransaction AutomationWriteResult.Conflict
                        if (previous != null && (expectedRevision != previous.revision || rule.instanceId != previous.instanceId))
                            return@withTransaction AutomationWriteResult.Conflict
                        if (previous == null && dao.countRules() >= MAX_RULES)
                            return@withTransaction AutomationWriteResult.Rejected("The rule limit has been reached.")
                        if (rule.maxExecutions < (previous?.executionCount ?: 0))
                            return@withTransaction AutomationWriteResult.Rejected("The limit cannot be below the completed claim count.")
                        if (previous?.revision == Long.MAX_VALUE)
                            return@withTransaction AutomationWriteResult.Rejected("This rule needs to be replaced.")
                        val now = System.currentTimeMillis()
                        val next = rule.copy(instanceId = previous?.instanceId ?: UUID.randomUUID().toString(),
                            enabled = false, revision = (previous?.revision ?: 0) + 1,
                            createdAtMs = previous?.createdAtMs ?: now, updatedAtMs = now,
                            executionCount = previous?.executionCount ?: 0, lastExecutionAtMs = previous?.lastExecutionAtMs,
                            eventCursor = AutomationEventCursor())
                        val payload = json.encodeToString(AutomationRule.serializer(), next)
                        if (payload.length > 65_536)
                            return@withTransaction AutomationWriteResult.Rejected("The rule definition is too large.")
                        val frozen = json.decodeFromString(AutomationRule.serializer(), payload)
                        val frozenError = AutomationRulePolicy.validate(frozen).firstOrNull()
                        if (frozenError != null) return@withTransaction AutomationWriteResult.Rejected(frozenError)
                        val row = entity(frozen, payload)
                        if (previous == null) dao.insertRule(row) else dao.updateRule(row)
                        AutomationWriteResult.Saved(frozen)
                    }
                }
            }
        }

    override suspend fun setEnabled(id: String, instanceId: String, enabled: Boolean, expectedRevision: Long): AutomationWriteResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                settings.withPrivacyWrite { current ->
                    if (current.privateMode) return@withPrivacyWrite AutomationWriteResult.Rejected("Private Mode blocks automation changes.")
                    database.withTransaction {
                        val row = dao.findRule(id) ?: return@withTransaction AutomationWriteResult.Conflict
                        val rule = decode(row) ?: return@withTransaction AutomationWriteResult.Rejected("The rule definition is unreadable.")
                        if (row.instanceId != instanceId || row.revision != expectedRevision || row.revision == Long.MAX_VALUE)
                            return@withTransaction AutomationWriteResult.Conflict
                        if (enabled) {
                            val error = AutomationRulePolicy.validate(rule).firstOrNull()
                            if (error != null) return@withTransaction AutomationWriteResult.Rejected(error)
                            if (row.executionCount >= row.maxExecutions)
                                return@withTransaction AutomationWriteResult.Rejected("The rule has reached its execution limit.")
                        }
                        val now = System.currentTimeMillis()
                        if (dao.setEnabled(id, instanceId, expectedRevision, enabled, now) != 1)
                            return@withTransaction AutomationWriteResult.Conflict
                        AutomationWriteResult.Saved(rule.copy(enabled = enabled, revision = expectedRevision + 1, updatedAtMs = now,
                            eventCursor = AutomationEventCursor()))
                    }
                }
            }
        }

    override suspend fun deleteRule(id: String, instanceId: String, expectedRevision: Long): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            settings.withPrivacyWrite { current -> !current.privateMode && dao.deleteRule(id, instanceId, expectedRevision) == 1 }
        }
    }

    override suspend fun recentRuns(ruleId: String?, limit: Int): List<AutomationRun> = withContext(Dispatchers.IO) {
        dao.recentRuns(ruleId, limit.coerceIn(1, 200)).map(::run)
    }

    override suspend fun observeEvent(id: String, instanceId: String, revision: Long, token: String?,
        nowMs: Long): AutomationWorkReference? = withContext(Dispatchers.IO) {
        mutex.withLock {
            settings.withPrivacyWrite { mode ->
                if (mode.privateMode || mode.automationsSuspended) return@withPrivacyWrite null
                database.withTransaction {
                    val row = dao.findRule(id) ?: return@withTransaction null
                    val rule = decode(row) ?: return@withTransaction null
                    if (row.instanceId != instanceId || row.revision != revision || !row.enabled ||
                        row.executionCount >= row.maxExecutions || nowMs < maxOf(row.createdAtMs, mode.automationResumeAfterMs) ||
                        (row.expiresAtMs != null && row.expiresAtMs <= nowMs)) return@withTransaction null
                    val (cursor, reference) = AutomationEventPolicy.transition(rule, token, nowMs, mode.automationResumeAfterMs)
                        ?: return@withTransaction null
                    val next = rule.copy(eventCursor = cursor)
                    dao.updateRule(entity(next, json.encodeToString(AutomationRule.serializer(), next)))
                    reference
                }
            }
        }
    }

    override suspend fun claimRun(id: String, instanceId: String, revision: Long, occurrenceKey: String,
        nowMs: Long): AutomationClaimResult = withContext(Dispatchers.IO) {
        if (!occurrence.matches(occurrenceKey) || nowMs < 0) return@withContext AutomationClaimResult.Skipped("INVALID_OCCURRENCE")
        mutex.withLock {
            settings.withPrivacyWrite { current ->
                if (current.privateMode) return@withPrivacyWrite AutomationClaimResult.Skipped("PRIVATE_MODE")
                database.withTransaction {
                    val row = dao.findRule(id) ?: return@withTransaction AutomationClaimResult.Skipped("MISSING_RULE")
                    if (row.instanceId != instanceId || row.revision != revision)
                        return@withTransaction AutomationClaimResult.Skipped("STALE_RULE")
                    val definition = decode(row) ?: return@withTransaction AutomationClaimResult.Skipped("INVALID_RULE")
                    if (dao.findOccurrence(id, occurrenceKey) != null) return@withTransaction AutomationClaimResult.Duplicate
                    if (dao.claimExecution(id, instanceId, revision, nowMs) != 1)
                        return@withTransaction AutomationClaimResult.Skipped("RULE_NOT_ELIGIBLE")
                    val entry = AutomationRunEntity(ruleId = id, ruleRevision = revision, occurrenceKey = occurrenceKey,
                        startedAtMs = nowMs, completedAtMs = null, status = AutomationRunStatus.RUNNING.name, reasonCode = null)
                    val runId = dao.insertRun(entry)
                    AutomationClaimResult.Claimed(run(entry.copy(id = runId)), definition.copy(
                        executionCount = definition.executionCount + 1, lastExecutionAtMs = nowMs))
                }
            }
        }
    }

    override suspend fun finishRun(runId: Long, status: AutomationRunStatus, reasonCode: String?, nowMs: Long): Boolean =
        withContext(Dispatchers.IO) {
            if (status == AutomationRunStatus.RUNNING || (reasonCode != null && !reason.matches(reasonCode))) return@withContext false
            mutex.withLock {
                settings.withPrivacyWrite { current ->
                    if (current.privateMode) return@withPrivacyWrite false
                    database.withTransaction {
                        val previous = dao.findRun(runId) ?: return@withTransaction false
                        dao.finishRun(runId, status.name, reasonCode,
                            if (status == AutomationRunStatus.NEEDS_USER) null else maxOf(nowMs, previous.startedAtMs)) == 1
                    }
                }
            }
        }

    private fun entity(rule: AutomationRule, payload: String) = AutomationRuleEntity(
        rule.id, rule.instanceId, payload, kind(rule.trigger), rule.schemaVersion, rule.revision, rule.enabled,
        rule.createdAtMs, rule.updatedAtMs, rule.executionCount, rule.maxExecutions, rule.cooldownMs,
        rule.expiresAtMs, rule.lastExecutionAtMs)

    private fun decode(row: AutomationRuleEntity): AutomationRule? {
        if (row.schemaVersion != 1 || row.payload.length > 65_536 || row.instanceId.isBlank() ||
            row.revision < 1 || row.executionCount !in 0..row.maxExecutions) return null
        val rule = runCatching { json.decodeFromString(AutomationRule.serializer(), row.payload) }.getOrNull() ?: return null
        if (rule.id != row.id || rule.schemaVersion != row.schemaVersion || kind(rule.trigger) != row.triggerKind ||
            rule.maxExecutions != row.maxExecutions || rule.cooldownMs != row.cooldownMs || rule.expiresAtMs != row.expiresAtMs)
            return null
        if (AutomationRulePolicy.validate(rule, nowMs = -1).isNotEmpty()) return null
        return rule.copy(instanceId = row.instanceId, enabled = row.enabled, revision = row.revision,
            createdAtMs = row.createdAtMs, updatedAtMs = row.updatedAtMs, executionCount = row.executionCount,
            lastExecutionAtMs = row.lastExecutionAtMs,
            eventCursor = if (rule.revision == row.revision) rule.eventCursor else AutomationEventCursor())
    }

    private fun run(row: AutomationRunEntity): AutomationRun = AutomationRun(
        row.id, row.ruleId, row.ruleRevision, row.occurrenceKey, row.startedAtMs, row.completedAtMs,
        runCatching { AutomationRunStatus.valueOf(row.status) }.getOrDefault(AutomationRunStatus.AMBIGUOUS),
        row.reasonCode)

    private fun kind(trigger: AutomationTrigger): String = when (trigger) {
        is AutomationTrigger.Schedule -> "schedule"
        is AutomationTrigger.AtTime -> "at_time"
        is AutomationTrigger.BatteryBelow -> "battery_below"
        is AutomationTrigger.WifiConnected -> "wifi_connected"
        is AutomationTrigger.BluetoothConnected -> "bluetooth_connected"
        is AutomationTrigger.CalendarBefore -> "calendar_before"
        is AutomationTrigger.DownloadedPdf -> "downloaded_pdf"
        is AutomationTrigger.VoicePhrase -> "voice_phrase"
        AutomationTrigger.Manual -> "manual"
    }

    companion object { const val MAX_RULES = 50 }
}
