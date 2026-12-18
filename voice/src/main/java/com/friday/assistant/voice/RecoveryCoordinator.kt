package com.friday.assistant.voice

import com.friday.assistant.core.orchestration.AgentTask
import com.friday.assistant.core.orchestration.FailureCategory
import com.friday.assistant.core.orchestration.StepStatus
import com.friday.assistant.core.orchestration.TaskStatus
import com.friday.assistant.core.orchestration.TaskStep
import com.friday.assistant.core.safety.AuthorizationEngine
import com.friday.assistant.tools.CapabilityRegistry
import com.friday.assistant.tools.ResultVerifier
import javax.inject.Inject
import javax.inject.Singleton

sealed interface RecoveryAction {
    data class RetryStep(val delayMs: Long, val reason: String) : RecoveryAction
    data class ReconcileFirst(val reason: String) : RecoveryAction
    data class FallbackCapability(val fallbackCapabilityId: String, val reason: String) : RecoveryAction
    data class AskUser(val prompt: String, val category: FailureCategory) : RecoveryAction
    data class Abort(val reason: String, val category: FailureCategory) : RecoveryAction
}

data class LiveRevisionOutcome(
    val accepted: Boolean,
    val updatedTask: AgentTask,
    val invalidatedApprovals: Int,
    val message: String
)

/**
 * Coordinates bounded recovery, failure taxonomy classification, ambiguous-outcome reconciliation,
 * live task revisions, and emergency approval invalidation (P3-7, §9.4, §9.5).
 */
@Singleton
class RecoveryCoordinator @Inject constructor(
    private val authorizationEngine: AuthorizationEngine,
    private val capabilityRegistry: CapabilityRegistry,
    private val resultVerifier: ResultVerifier
) {
    fun decideStepRecovery(
        task: AgentTask,
        step: TaskStep,
        errorMessage: String?,
        repeatedFailureCountForStep: Int
    ): RecoveryAction {
        val category = resultVerifier.inferFailureCategory(errorMessage, step.verificationEvidence)

        // Never blindly retry a potentially completed non-idempotent external action (§9.5)
        if (!step.idempotent && category.requiresReconciliationIfNonIdempotent) {
            return RecoveryAction.ReconcileFirst(
                reason = "Outcome of non-idempotent step '${step.capability}' is ${category.name}; reconciling before any retry"
            )
        }

        if (category.requiresUserIntervention) {
            return RecoveryAction.AskUser(
                prompt = buildUserGuidance(step, category, errorMessage),
                category = category
            )
        }

        val fallbackId = capabilityRegistry.findCapability(step.capability)?.fallbackStrategy
        if (!fallbackId.isNullOrBlank() &&
            capabilityRegistry.findTool(fallbackId) != null &&
            task.replanCount < task.constraints.maxReplans
        ) {
            return RecoveryAction.FallbackCapability(
                fallbackCapabilityId = fallbackId,
                reason = "Switching '${step.capability}' to fallback '$fallbackId' after ${category.name}"
            )
        }

        val withinRetryBudget = step.retryCount < task.constraints.maxRetriesPerStep &&
            repeatedFailureCountForStep < MAX_REPEATED_IDENTICAL_FAILURES

        if (withinRetryBudget && category.isSafelyRetryableWhenIdempotent && step.idempotent) {
            val backoffMs = (250L * (step.retryCount + 1)).coerceAtMost(2_000L)
            return RecoveryAction.RetryStep(
                delayMs = backoffMs,
                reason = "Retrying idempotent step '${step.capability}' (${step.retryCount + 1}/${task.constraints.maxRetriesPerStep})"
            )
        }

        return RecoveryAction.Abort(
            reason = errorMessage ?: "Step '${step.capability}' failed (${category.name})",
            category = category
        )
    }

    /**
     * Live task revision (§9.4):
     * 1. Increments revision
     * 2. Invalidates outdated approvals bound to older revisions
     * 3. Preserves completed unrelated steps
     * 4. Resets revised/dependent pending steps so fresh authorization & verification run
     */
    fun applyLiveRevision(
        task: AgentTask,
        revisedGoal: String,
        targetStepIds: Set<String> = emptySet(),
        stepTransformer: (TaskStep) -> TaskStep
    ): LiveRevisionOutcome {
        if (task.status.isTerminal) {
            return LiveRevisionOutcome(
                accepted = false,
                updatedTask = task,
                invalidatedApprovals = 0,
                message = "Task already finished (${task.status}); cannot revise completed work."
            )
        }
        if (task.replanCount >= task.constraints.maxReplans) {
            return LiveRevisionOutcome(
                accepted = false,
                updatedTask = task,
                invalidatedApprovals = 0,
                message = "Replan limit reached (${task.constraints.maxReplans})."
            )
        }

        val newRevision = task.revision + 1L
        val invalidated = authorizationEngine.invalidateForTaskRevision(task.id, newRevision)

        // Identify steps directly targeted + any downstream dependents
        val affectedIds = collectAffectedStepIds(task.steps, targetStepIds)
        val updatedSteps = task.steps.map { step ->
            val directlyAffected = targetStepIds.isEmpty() || step.id in affectedIds
            if (!directlyAffected || step.status == StepStatus.COMPLETED) {
                step // Preserve completed unrelated steps!
            } else {
                val transformed = stepTransformer(step)
                transformed.copy(
                    status = StepStatus.PENDING,
                    retryCount = 0,
                    lastError = null,
                    lastFailureCategory = null,
                    verificationEvidence = null,
                    idempotencyKey = "${task.id}:r$newRevision:${step.id}:${transformed.capability}"
                )
            }
        }

        val revisedTask = task.copy(
            goal = revisedGoal,
            revision = newRevision,
            steps = updatedSteps,
            status = TaskStatus.RECOVERING,
            updatedAt = System.currentTimeMillis(),
            replanCount = task.replanCount + 1
        )
        return LiveRevisionOutcome(
            accepted = true,
            updatedTask = revisedTask,
            invalidatedApprovals = invalidated,
            message = "Updated task to revision $newRevision (invalidated $invalidated prior approval(s))"
        )
    }

    fun emergencyStop(task: AgentTask?): AgentTask? {
        authorizationEngine.emergencyStopInvalidateAll()
        if (task == null || task.status.isTerminal) return task
        return task.copy(
            status = TaskStatus.CANCELLED,
            updatedAt = System.currentTimeMillis(),
            steps = task.steps.map { step ->
                if (step.status.isTerminal) step else step.copy(status = StepStatus.CANCELLED)
            }
        )
    }

    private fun collectAffectedStepIds(steps: List<TaskStep>, seeds: Set<String>): Set<String> {
        if (seeds.isEmpty()) return steps.map { it.id }.toSet()
        val affected = seeds.toMutableSet()
        var changed = true
        while (changed) {
            changed = false
            steps.forEach { step ->
                if (step.id !in affected && step.dependencies.any { it in affected }) {
                    affected += step.id
                    changed = true
                }
            }
        }
        return affected
    }

    private fun buildUserGuidance(
        step: TaskStep,
        category: FailureCategory,
        detail: String?
    ): String = when (category) {
        FailureCategory.PERMISSION_DENIED ->
            "Permission is needed before I can run ${step.capability}. ${detail ?: "Please grant the required permission in Settings."}"
        FailureCategory.AUTHENTICATION_EXPIRED ->
            "Authentication expired for ${step.capability}. Please reconnect or update credentials."
        FailureCategory.MISSING_APPLICATION ->
            "A required app for ${step.capability} is not installed on this device."
        FailureCategory.AMBIGUOUS_ENTITY ->
            "I found multiple matches for ${step.capability}. Which one did you mean?"
        FailureCategory.DEVICE_LOCKED ->
            "Please unlock the device so I can complete ${step.capability}."
        FailureCategory.POLICY_DENIAL ->
            detail ?: "${step.capability} is blocked by Friday's safety policy."
        FailureCategory.UNSUPPORTED_CAPABILITY ->
            "${step.capability} is not supported on this device configuration."
        FailureCategory.UNKNOWN_EXTERNAL_OUTCOME ->
            "The outcome of ${step.capability} could not be confirmed. Please verify before retrying."
        else -> detail ?: "Action ${step.capability} needs your input to continue."
    }

    companion object {
        const val MAX_REPEATED_IDENTICAL_FAILURES = 2
    }
}
