package com.friday.assistant.core.orchestration

import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Shared resource locks so concurrent safe steps execute in parallel while conflicting
 * hardware or UI operations serialize cleanly (§9.2).
 */
@Serializable
enum class ResourceLock {
    MICROPHONE,
    SCREEN_FOCUS,
    CAMERA,
    AUDIO_PLAYBACK,
    COMPANION_LINK,
    FILESYSTEM_WRITE
}

/**
 * Distinguishes levels of externally observable proof (§9.3).
 * Never report "delivered" or "sent" from unverified tool exit status alone.
 */
@Serializable
enum class OutcomeStage {
    NONE,
    HANDOFF,
    SUBMITTED,
    ACCEPTED,
    DELIVERED,
    VERIFIED,
    AMBIGUOUS,
    FAILED,
    CANCELLED;

    val isConfirmedSuccess: Boolean
        get() = this == HANDOFF || this == SUBMITTED || this == ACCEPTED || this == DELIVERED || this == VERIFIED
}

@Serializable
data class VerificationEvidence(
    val verified: Boolean,
    val stage: OutcomeStage,
    val detail: String,
    val observableSource: String = "tool_verify",
    val timestampMs: Long = System.currentTimeMillis(),
    val needsReconciliation: Boolean = stage == OutcomeStage.AMBIGUOUS
)

/**
 * §9.5 failure taxonomy for deterministic bounded recovery and safe user reporting.
 */
@Serializable
enum class FailureCategory(
    val isSafelyRetryableWhenIdempotent: Boolean,
    val requiresReconciliationIfNonIdempotent: Boolean,
    val requiresUserIntervention: Boolean
) {
    PERMISSION_DENIED(false, false, true),
    AUTHENTICATION_EXPIRED(false, false, true),
    NETWORK_UNAVAILABLE(true, true, false),
    PROVIDER_TIMEOUT(true, true, false),
    RATE_LIMIT(true, true, false),
    UNSUPPORTED_CAPABILITY(false, false, true),
    MISSING_APPLICATION(false, false, true),
    APPLICATION_UI_CHANGED(true, false, false),
    AMBIGUOUS_ENTITY(false, false, true),
    STALE_CONTEXT(true, false, false),
    INVALID_TOOL_ARGUMENTS(false, false, false),
    UNAVAILABLE_MICROPHONE(true, false, false),
    AUDIO_ROUTE_CHANGED(true, false, false),
    DEVICE_LOCKED(false, false, true),
    THERMAL_LIMITATION(true, false, false),
    INSUFFICIENT_MEMORY(false, false, false),
    PARTIAL_EXECUTION(false, true, false),
    UNKNOWN_EXTERNAL_OUTCOME(false, true, true),
    POLICY_DENIAL(false, false, true)
}

@Serializable
data class Condition(
    val id: String,
    val description: String,
    val type: String = "STATE_CHECK",
    val targetKey: String = "",
    val expectedValue: String = ""
)

@Serializable
enum class TaskStatus {
    CREATED,
    PLANNED,
    VALIDATED,
    AWAITING_AUTHORIZATION,
    RUNNING,
    PAUSED,
    RECOVERING,
    COMPLETED,
    FAILED,
    CANCELLED;

    val isTerminal: Boolean
        get() = this == COMPLETED || this == FAILED || this == CANCELLED
}

@Serializable
enum class StepStatus {
    PENDING,
    BLOCKED,
    AWAITING_AUTHORIZATION,
    RUNNING,
    COMPLETED,
    AMBIGUOUS,
    FAILED,
    SKIPPED,
    CANCELLED;

    val isTerminal: Boolean
        get() = this == COMPLETED || this == FAILED || this == SKIPPED || this == CANCELLED
}

@Serializable
data class TaskConstraints(
    val deadlineMs: Long = 90_000L,
    val maxRetriesPerStep: Int = 2,
    val maxReplans: Int = 3,
    val privacySensitive: Boolean = false,
    val offlineOnly: Boolean = false,
    val allowConcurrentSafeSteps: Boolean = true,
    val maxUiSteps: Int = 15
)

data class TaskStep(
    val id: String,
    val capability: String,
    val arguments: JsonObject,
    val dependencies: Set<String> = emptySet(),
    val risk: RiskLevel = RiskLevel.LOW,
    val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL,
    val preconditions: List<Condition> = emptyList(),
    val postconditions: List<Condition> = emptyList(),
    val timeoutMs: Long = 15_000L,
    val idempotencyKey: String? = null,
    val idempotent: Boolean = false,
    val resourceLocks: Set<ResourceLock> = emptySet(),
    val requiredPermissions: List<String> = emptyList(),
    val status: StepStatus = StepStatus.PENDING,
    val retryCount: Int = 0,
    val lastError: String? = null,
    val lastFailureCategory: FailureCategory? = null,
    val verificationEvidence: VerificationEvidence? = null
)

data class AgentTask(
    val id: String,
    val goal: String,
    val revision: Long = 1L,
    val steps: List<TaskStep>,
    val constraints: TaskConstraints = TaskConstraints(),
    val status: TaskStatus = TaskStatus.CREATED,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val replanCount: Int = 0,
    val activeStepId: String? = null
)
