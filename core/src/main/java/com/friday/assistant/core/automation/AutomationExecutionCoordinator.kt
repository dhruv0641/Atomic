package com.friday.assistant.core.automation

import kotlinx.coroutines.*

data class AutomationEnvironment(
    val nowMs: Long,
    val privateMode: Boolean = false,
    val suspended: Boolean = false,
    val resumeAfterMs: Long = 0,
    val charging: Boolean? = null,
    val unmeteredNetwork: Boolean = false,
    val batteryPercent: Int? = null,
    val permissionsGranted: Boolean = true
)

fun interface AutomationEnvironmentProvider { suspend fun snapshot(rule: AutomationRule): AutomationEnvironment }
data class AutomationActionOutcome(val status: AutomationRunStatus, val reasonCode: String)
interface AutomationActionPerformer {
    fun supports(action: AutomationAction): Boolean
    suspend fun perform(rule: AutomationRule, action: AutomationAction): AutomationActionOutcome
    suspend fun requestUserReview(rule: AutomationRule) {}
}

enum class AutomationJobDisposition { COMPLETED, SKIPPED, NEEDS_USER, FAILED, RETRY }
data class AutomationJobOutcome(val disposition: AutomationJobDisposition, val reasonCode: String)
fun interface AutomationJobRunner { suspend fun run(reference: AutomationWorkReference): AutomationJobOutcome }

/** Background execution never resets conversation authorization or emergency-stop state. */
class AutomationExecutionCoordinator(
    private val store: AutomationStore,
    private val environment: AutomationEnvironmentProvider,
    private val performer: AutomationActionPerformer,
    private val eventVerifier: AutomationEventVerifier = AutomationEventVerifier { _, _ -> false },
    private val loopGuard: AutomationLoopGuard = AutomationLoopGuard()
) : AutomationJobRunner {
    override suspend fun run(reference: AutomationWorkReference): AutomationJobOutcome {
        if (!reference.isValid()) return skipped("INVALID_REFERENCE")
        val rule = store.getRule(reference.ruleId) ?: return skipped("MISSING_RULE")
        if (!current(rule, reference)) return skipped("STALE_RULE")
        val initial = environment.snapshot(rule)
        if (initial.privateMode || initial.suspended) return skipped("AUTOMATIONS_PAUSED")
        val validOccurrence = if (reference.eventKey == null) AutomationSchedulePolicy.matches(rule.trigger, reference.plannedAtMs)
            else AutomationEventPolicy.pendingMatches(rule, reference) && eventVerifier.verify(rule, reference)
        if (!validOccurrence) return skipped("INVALID_OCCURRENCE")
        if (reference.plannedAtMs < maxOf(initial.resumeAfterMs, rule.createdAtMs)) return skipped("OLD_OCCURRENCE")
        if (reference.plannedAtMs > initial.nowMs) return AutomationJobOutcome(AutomationJobDisposition.RETRY, "NOT_DUE")
        if (initial.nowMs - reference.plannedAtMs > AutomationSchedulePolicy.deliveryWindowMs(rule.trigger))
            return skipped("MISSED_WINDOW")
        if (!conditions(rule, initial)) return skipped("CONDITIONS_NOT_MET")
        val marker = currentCoroutineContext()[AutomationExecutionMarker]
        val loopBlock = loopGuard.tryAcquire(rule.id, initial.nowMs, marker?.depth ?: 0)
        if (loopBlock != null) return skipped(loopBlock)
        val claim = store.claimRun(rule.id, rule.instanceId, rule.revision, reference.occurrenceKey, initial.nowMs)
        if (claim !is AutomationClaimResult.Claimed) return skipped(
            if (claim is AutomationClaimResult.Duplicate) "DUPLICATE" else (claim as AutomationClaimResult.Skipped).reasonCode)
        return withContext(AutomationExecutionMarker((marker?.depth ?: 0) + 1, marker?.originRuleId ?: rule.id)) {
            executeClaimed(rule, reference, claim, initial)
        }
    }

    private suspend fun executeClaimed(
        rule: AutomationRule,
        reference: AutomationWorkReference,
        claim: AutomationClaimResult.Claimed,
        initial: AutomationEnvironment
    ): AutomationJobOutcome {
        var completed = 0
        var attempted = false
        try {
            if (!initial.permissionsGranted || rule.actions.any { !performer.supports(it) }) {
                finish(claim.run.id, rule, AutomationRunStatus.NEEDS_USER, "USER_ACTION_REQUIRED")
                performer.requestUserReview(rule)
                return AutomationJobOutcome(AutomationJobDisposition.NEEDS_USER, "USER_ACTION_REQUIRED")
            }
            for (action in rule.actions) {
                currentCoroutineContext().ensureActive()
                val fresh = store.getRule(rule.id)
                val state = environment.snapshot(rule)
                if (fresh == null || !current(fresh, reference) || state.privateMode || state.suspended ||
                    (fresh.expiresAtMs != null && fresh.expiresAtMs <= state.nowMs) || !conditions(fresh, state) ||
                    (reference.eventKey != null && (!AutomationEventPolicy.pendingMatches(fresh, reference) ||
                        !eventVerifier.verify(fresh, reference)))) {
                    finish(claim.run.id, rule, if (completed == 0) AutomationRunStatus.CANCELLED else AutomationRunStatus.AMBIGUOUS, "RULE_CHANGED")
                    return skipped("RULE_CHANGED")
                }
                if (!state.permissionsGranted) {
                    finish(claim.run.id, rule, if (completed == 0) AutomationRunStatus.NEEDS_USER else AutomationRunStatus.AMBIGUOUS, "MISSING_PERMISSION")
                    return AutomationJobOutcome(AutomationJobDisposition.NEEDS_USER, "MISSING_PERMISSION")
                }
                attempted = true
                val outcome = performer.perform(fresh, action)
                if (outcome.status != AutomationRunStatus.SUCCEEDED) {
                    val status = if (completed > 0 && outcome.status == AutomationRunStatus.FAILED)
                        AutomationRunStatus.AMBIGUOUS else outcome.status
                    finish(claim.run.id, rule, status, outcome.reasonCode)
                    return AutomationJobOutcome(
                        if (status == AutomationRunStatus.NEEDS_USER) AutomationJobDisposition.NEEDS_USER else AutomationJobDisposition.FAILED,
                        outcome.reasonCode)
                }
                completed++
            }
            finish(claim.run.id, rule, AutomationRunStatus.SUCCEEDED, "DELIVERED")
            return AutomationJobOutcome(AutomationJobDisposition.COMPLETED, "DELIVERED")
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                withTimeoutOrNull(3000) {
                    finish(claim.run.id, rule, if (!attempted) AutomationRunStatus.CANCELLED else AutomationRunStatus.AMBIGUOUS, "INTERRUPTED")
                }
            }
            throw cancelled
        } catch (_: Exception) {
            finish(claim.run.id, rule, if (!attempted) AutomationRunStatus.FAILED else AutomationRunStatus.AMBIGUOUS, "DELIVERY_FAILED")
            return AutomationJobOutcome(AutomationJobDisposition.FAILED, "DELIVERY_FAILED")
        }
    }

    private suspend fun finish(id: Long, rule: AutomationRule, status: AutomationRunStatus, code: String) {
        try {
            val current = environment.snapshot(rule)
            if (!current.privateMode) store.finishRun(id, status, code, current.nowMs)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) { /* A claimed run remains non-replayable even if final persistence fails. */ }
    }

    private fun current(rule: AutomationRule, ref: AutomationWorkReference): Boolean =
        rule.enabled && rule.id == ref.ruleId && rule.instanceId == ref.instanceId && rule.revision == ref.revision

    private fun conditions(rule: AutomationRule, state: AutomationEnvironment): Boolean =
        (rule.conditions.charging == null || rule.conditions.charging == state.charging) &&
            (!rule.conditions.unmeteredNetwork || state.unmeteredNetwork) &&
            (rule.conditions.batteryAtLeast == null || (state.batteryPercent ?: -1) >= rule.conditions.batteryAtLeast) &&
            !AutomationSchedulePolicy.quietAt(rule.quietHours, state.nowMs)

    private fun skipped(code: String) = AutomationJobOutcome(AutomationJobDisposition.SKIPPED, code)
}
