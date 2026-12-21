package com.friday.assistant.core.automation

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AutomationExecutionCoordinatorTest {
    private class Store : AutomationStore {
        var rule = AutomationRule(id = "fixture", title = "Fixture", trigger = AutomationTrigger.AtTime(1000),
            actions = listOf(AutomationAction("safe")), enabled = true, instanceId = "instance", revision = 2,
            createdAtMs = 1)
        var claims = 0
        var claimed = false
        var terminal: AutomationRunStatus? = null
        override fun observeRules() = flowOf(listOf(rule))
        override suspend fun getRule(id: String) = rule.takeIf { it.id == id }
        override suspend fun saveDraft(rule: AutomationRule, expectedRevision: Long?) = AutomationWriteResult.Conflict
        override suspend fun setEnabled(id: String, instanceId: String, enabled: Boolean, expectedRevision: Long) = AutomationWriteResult.Conflict
        override suspend fun deleteRule(id: String, instanceId: String, expectedRevision: Long) = false
        override suspend fun recentRuns(ruleId: String?, limit: Int) = emptyList<AutomationRun>()
        override suspend fun observeEvent(id: String, instanceId: String, revision: Long, token: String?, nowMs: Long): AutomationWorkReference? = null
        override suspend fun claimRun(id: String, instanceId: String, revision: Long, occurrenceKey: String, nowMs: Long): AutomationClaimResult {
            claims++
            if (claimed) return AutomationClaimResult.Duplicate
            claimed = true
            return AutomationClaimResult.Claimed(AutomationRun(1, id, revision, occurrenceKey, nowMs,
                status = AutomationRunStatus.RUNNING), rule)
        }
        override suspend fun finishRun(runId: Long, status: AutomationRunStatus, reasonCode: String?, nowMs: Long): Boolean {
            terminal = status
            return true
        }
    }
    private class Performer : AutomationActionPerformer {
        var calls = 0
        var reviews = 0
        var effect: suspend () -> Unit = {}
        override fun supports(action: AutomationAction) = action.capability == "safe"
        override suspend fun perform(rule: AutomationRule, action: AutomationAction): AutomationActionOutcome {
            calls++
            effect()
            return AutomationActionOutcome(AutomationRunStatus.SUCCEEDED, "OBSERVED")
        }
        override suspend fun requestUserReview(rule: AutomationRule) { reviews++ }
    }
    private val ref = AutomationWorkReference("fixture", "instance", 2, 1000)

    @Test fun sameOccurrenceFromAlarmAndBackupExecutesOnce() = runTest {
        val store = Store(); val performer = Performer()
        val coordinator = AutomationExecutionCoordinator(store, { AutomationEnvironment(1001) }, performer)
        assertEquals(AutomationJobDisposition.COMPLETED, coordinator.run(ref).disposition)
        assertEquals("DUPLICATE", coordinator.run(ref).reasonCode)
        assertEquals(1, performer.calls)
        assertEquals(AutomationRunStatus.SUCCEEDED, store.terminal)
    }

    @Test fun privateSuspendedOldAndStaleReferencesNeverClaim() = runTest {
        for (state in listOf(AutomationEnvironment(1001, privateMode = true),
            AutomationEnvironment(1001, suspended = true), AutomationEnvironment(1001, resumeAfterMs = 1001))) {
            val store = Store(); val performer = Performer()
            AutomationExecutionCoordinator(store, { state }, performer).run(ref)
            assertEquals(0, store.claims); assertEquals(0, performer.calls)
        }
        val store = Store()
        assertEquals("STALE_RULE", AutomationExecutionCoordinator(store, { AutomationEnvironment(1001) }, Performer())
            .run(ref.copy(instanceId = "recreated")).reasonCode)
        assertEquals(0, store.claims)
    }

    @Test fun unsupportedStepBlocksWholePlanAndNeverBecomesImplicitAuthorization() = runTest {
        val store = Store()
        store.rule = store.rule.copy(actions = listOf(AutomationAction("safe"), AutomationAction("send_sms")))
        val performer = Performer()
        val coordinator = AutomationExecutionCoordinator(store, { AutomationEnvironment(1001) }, performer)
        assertEquals(AutomationJobDisposition.NEEDS_USER, coordinator.run(ref).disposition)
        assertEquals(0, performer.calls); assertEquals(1, performer.reviews)
        assertEquals(AutomationRunStatus.NEEDS_USER, store.terminal)
        coordinator.run(ref)
        assertEquals(1, performer.reviews)
    }

    @Test fun missingPermissionsAndConditionsCannotExecute() = runTest {
        val store = Store(); val performer = Performer()
        val coordinator = AutomationExecutionCoordinator(store, { AutomationEnvironment(1001, permissionsGranted = false) }, performer)
        assertEquals(AutomationJobDisposition.NEEDS_USER, coordinator.run(ref).disposition)
        assertEquals(0, performer.calls)
        val chargingStore = Store()
        chargingStore.rule = chargingStore.rule.copy(conditions = AutomationConditions(charging = true))
        assertEquals("CONDITIONS_NOT_MET", AutomationExecutionCoordinator(chargingStore,
            { AutomationEnvironment(1001, charging = false) }, performer).run(ref).reasonCode)
        assertEquals(0, chargingStore.claims)
    }

    @Test fun cancellationDuringActionIsAmbiguousAndCannotReplay() = runTest {
        val store = Store(); val performer = Performer()
        performer.effect = { throw CancellationException("fixture interruption") }
        val coordinator = AutomationExecutionCoordinator(store, { AutomationEnvironment(1001) }, performer)
        try { coordinator.run(ref); fail("Cancellation must propagate") } catch (_: CancellationException) {}
        assertEquals(AutomationRunStatus.AMBIGUOUS, store.terminal)
        coordinator.run(ref)
        assertEquals(1, performer.calls)
    }

    @Test fun permissionAndPrivacyAreRecheckedBetweenActions() = runTest {
        val store = Store()
        store.rule = store.rule.copy(actions = listOf(AutomationAction("safe"), AutomationAction("safe")))
        val performer = Performer()
        var privateMode = false
        performer.effect = { privateMode = true }
        val coordinator = AutomationExecutionCoordinator(store, { AutomationEnvironment(1001, privateMode = privateMode) }, performer)
        coordinator.run(ref)
        assertEquals(1, performer.calls)
        assertNull("Private Mode must not persist completion", store.terminal)
        assertEquals("AUTOMATIONS_PAUSED", coordinator.run(ref).reasonCode)
    }

    @Test fun futureInvalidAndExpiredDeliveryWindowsNeverClaim() = runTest {
        val store = Store()
        val future = AutomationExecutionCoordinator(store, { AutomationEnvironment(999) }, Performer())
        assertEquals(AutomationJobDisposition.RETRY, future.run(ref).disposition)
        assertEquals("INVALID_OCCURRENCE", future.run(ref.copy(plannedAtMs = 1001)).reasonCode)
        assertEquals("MISSED_WINDOW", AutomationExecutionCoordinator(store,
            { AutomationEnvironment(1000 + 24 * 3_600_000L + 1) }, Performer()).run(ref).reasonCode)
        assertEquals(0, store.claims)
    }
}
