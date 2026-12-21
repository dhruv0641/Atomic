package com.friday.assistant.core.automation

import kotlinx.coroutines.flow.Flow

sealed interface AutomationWriteResult {
    data class Saved(val rule: AutomationRule) : AutomationWriteResult
    data class Rejected(val reason: String) : AutomationWriteResult
    data object Conflict : AutomationWriteResult
}

sealed interface AutomationClaimResult {
    data class Claimed(val run: AutomationRun, val rule: AutomationRule) : AutomationClaimResult
    data object Duplicate : AutomationClaimResult
    data class Skipped(val reasonCode: String) : AutomationClaimResult
}

interface AutomationStore {
    fun observeRules(): Flow<List<AutomationRule>>
    suspend fun getRule(id: String): AutomationRule?
    /** New/edited definitions are always disabled until explicitly activated. */
    suspend fun saveDraft(rule: AutomationRule, expectedRevision: Long? = null): AutomationWriteResult
    suspend fun setEnabled(id: String, instanceId: String, enabled: Boolean, expectedRevision: Long): AutomationWriteResult
    suspend fun deleteRule(id: String, instanceId: String, expectedRevision: Long): Boolean
    suspend fun recentRuns(ruleId: String? = null, limit: Int = 100): List<AutomationRun>
    /** Atomic edge checkpoint; token is opaque context metadata, not notification/document text. */
    suspend fun observeEvent(id: String, instanceId: String, revision: Long, token: String?,
        nowMs: Long = System.currentTimeMillis()): AutomationWorkReference?
    /** Claims enforce revision, enabled/expiry, cooldown, count and occurrence deduplication. */
    suspend fun claimRun(id: String, instanceId: String, revision: Long, occurrenceKey: String, nowMs: Long = System.currentTimeMillis()): AutomationClaimResult
    suspend fun finishRun(runId: Long, status: AutomationRunStatus, reasonCode: String? = null,
        nowMs: Long = System.currentTimeMillis()): Boolean
}
