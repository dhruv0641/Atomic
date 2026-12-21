package com.friday.assistant.core.automation

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class AutomationSafetyPolicyTest {

    @Test fun loopGuardBlocksReentrancyAndEnforcesGlobalAndPerRuleWindows() {
        val guard = AutomationLoopGuard(AutomationBurstLimits(globalMaxPerMinute = 5, ruleMaxPerHour = 2, maxChainDepth = 1))
        assertEquals("LOOP_REENTRANCY_BLOCKED", guard.tryAcquire("r1", 10_000, currentDepth = 1))
        assertNull(guard.tryAcquire("r1", 10_000))
        assertNull(guard.tryAcquire("r1", 20_000))
        assertEquals("RULE_RATE_LIMITED", guard.tryAcquire("r1", 30_000))
        // Different rules can still run up to global per-minute limit.
        assertNull(guard.tryAcquire("r2", 31_000))
        assertNull(guard.tryAcquire("r3", 32_000))
        assertNull(guard.tryAcquire("r4", 33_000))
        assertEquals("GLOBAL_RATE_LIMITED", guard.tryAcquire("r5", 34_000))
        // After 61 seconds global window clears, while r1's 1-hour limit remains active.
        assertNull(guard.tryAcquire("r5", 71_000))
        assertEquals("RULE_RATE_LIMITED", guard.tryAcquire("r1", 72_000))
        // After 1 hour r1 resets.
        assertNull(guard.tryAcquire("r1", 3_620_001))
    }

    @Test fun batteryHysteresisPreventsThresholdJitterStorms() {
        val guard = AutomationLoopGuard(AutomationBurstLimits(batteryHysteresisPercent = 3))
        assertNull(guard.batteryLowToken(20, 20, currentlyLow = false))
        assertEquals("battery_low", guard.batteryLowToken(19, 20, currentlyLow = false))
        // Stays latched across 19 -> 20 -> 22 jitter.
        assertEquals("battery_low", guard.batteryLowToken(20, 20, currentlyLow = true))
        assertEquals("battery_low", guard.batteryLowToken(22, 20, currentlyLow = true))
        // Clears only once reaching threshold + hysteresis (23%).
        assertNull(guard.batteryLowToken(23, 20, currentlyLow = true))
        // Re-arms cleanly when dropping below threshold again.
        assertEquals("battery_low", guard.batteryLowToken(19, 20, currentlyLow = false))
        // Invalid values fail closed.
        assertNull(guard.batteryLowToken(-1, 20, currentlyLow = false))
        assertNull(guard.batteryLowToken(105, 20, currentlyLow = true))
    }

    @Test fun quietHoursHandleOvernightRangesAndInvalidZonesFailClosed() {
        val utc = "UTC"
        val overnight = AutomationQuietHours(startMinute = 22 * 60, endMinute = 7 * 60, zoneId = utc)
        val at23 = LocalDate.of(2026, 5, 1).atTime(23, 0).atZone(ZoneId.of(utc)).toInstant().toEpochMilli()
        val at0659 = LocalDate.of(2026, 5, 2).atTime(6, 59).atZone(ZoneId.of(utc)).toInstant().toEpochMilli()
        val at0700 = LocalDate.of(2026, 5, 2).atTime(7, 0).atZone(ZoneId.of(utc)).toInstant().toEpochMilli()
        assertTrue(AutomationSchedulePolicy.quietAt(overnight, at23))
        assertTrue(AutomationSchedulePolicy.quietAt(overnight, at0659))
        assertFalse(AutomationSchedulePolicy.quietAt(overnight, at0700))

        val daytime = AutomationQuietHours(startMinute = 9 * 60, endMinute = 17 * 60, zoneId = utc)
        val at12 = LocalDate.of(2026, 5, 2).atTime(12, 0).atZone(ZoneId.of(utc)).toInstant().toEpochMilli()
        assertTrue(AutomationSchedulePolicy.quietAt(daytime, at12))
        assertFalse(AutomationSchedulePolicy.quietAt(daytime, at0700))

        assertTrue(AutomationSchedulePolicy.quietAt(overnight.copy(zoneId = "Invalid/Zone"), at12))
    }

    @Test fun missedRecurringOccurrencesCoalesceToSingleCatchUpAndRespectDstZone() {
        val ny = ZoneId.of("America/New_York")
        // Spring forward gap: 2026-03-08 02:30 does not exist; shifts to 03:30 EDT.
        val gapTrigger = AutomationTrigger.Schedule(minuteOfDay = 2 * 60 + 30, zoneId = ny.id)
        val beforeGap = LocalDate.of(2026, 3, 8).atTime(1, 0).atZone(ny).toInstant().toEpochMilli()
        val gapAt = AutomationSchedulePolicy.nextAt(gapTrigger, beforeGap)!!
        assertEquals(LocalTime.of(3, 30), Instant.ofEpochMilli(gapAt).atZone(ny).toLocalTime())
        assertTrue(AutomationSchedulePolicy.matches(gapTrigger, gapAt))

        // Fall back overlap: 2026-11-01 01:30 occurs twice; selects earlier offset once.
        val overlapTrigger = AutomationTrigger.Schedule(minuteOfDay = 1 * 60 + 30, zoneId = ny.id)
        val beforeOverlap = LocalDate.of(2026, 11, 1).atTime(0, 0).atZone(ny).toInstant().toEpochMilli()
        val firstOverlap = AutomationSchedulePolicy.nextAt(overlapTrigger, beforeOverlap)!!
        val nextAfterOverlap = AutomationSchedulePolicy.nextAt(overlapTrigger, firstOverlap)!!
        // Next occurrence must be next calendar day, NOT the second 01:30 on Nov 1.
        assertEquals(LocalDate.of(2026, 11, 2), Instant.ofEpochMilli(nextAfterOverlap).atZone(ny).toLocalDate())

        // Phone offline for 3 days: lowerBound = now - 1h yields only today's occurrence (coalesced).
        val now = LocalDate.of(2026, 5, 10).atTime(9, 20).atZone(ny).toInstant().toEpochMilli()
        val dailyMorning = AutomationTrigger.Schedule(minuteOfDay = 9 * 60, zoneId = ny.id)
        val catchUp = AutomationSchedulePolicy.nextAt(dailyMorning, now - AutomationSchedulePolicy.deliveryWindowMs(dailyMorning))!!
        assertEquals(LocalDate.of(2026, 5, 10), Instant.ofEpochMilli(catchUp).atZone(ny).toLocalDate())
    }

    @Test fun coordinatorBlocksReentrantAutomationExecution(): Unit = runBlocking {
        val now = LocalDate.of(2026, 5, 10).atTime(9, 0).atZone(ZoneId.of("UTC")).toInstant().toEpochMilli()
        val rule = AutomationRule(
            id = "r1",
            title = "Loop test",
            trigger = AutomationTrigger.AtTime(now),
            actions = listOf(AutomationAction("notify_reminder")),
            enabled = true,
            instanceId = "inst",
            revision = 1,
            createdAtMs = now - 10_000,
            updatedAtMs = now - 10_000
        )
        var performCalls = 0
        val fakeStore = object : AutomationStore {
            override fun observeRules() = kotlinx.coroutines.flow.flowOf(listOf(rule))
            override suspend fun getRule(id: String) = rule.takeIf { it.id == id }
            override suspend fun saveDraft(rule: AutomationRule, expectedRevision: Long?) = AutomationWriteResult.Conflict
            override suspend fun setEnabled(id: String, instanceId: String, enabled: Boolean, expectedRevision: Long) = AutomationWriteResult.Conflict
            override suspend fun deleteRule(id: String, instanceId: String, expectedRevision: Long) = false
            override suspend fun recentRuns(ruleId: String?, limit: Int) = emptyList<AutomationRun>()
            override suspend fun observeEvent(id: String, instanceId: String, revision: Long, token: String?, nowMs: Long) = null
            override suspend fun claimRun(id: String, instanceId: String, revision: Long, occurrenceKey: String, nowMs: Long) =
                AutomationClaimResult.Claimed(AutomationRun(1, id, revision, occurrenceKey, nowMs, null, AutomationRunStatus.RUNNING), rule)
            override suspend fun finishRun(runId: Long, status: AutomationRunStatus, reasonCode: String?, nowMs: Long) = true
        }
        val coordinator = AutomationExecutionCoordinator(
            store = fakeStore,
            environment = { AutomationEnvironment(nowMs = now) },
            performer = object : AutomationActionPerformer {
                override fun supports(action: AutomationAction) = true
                override suspend fun perform(rule: AutomationRule, action: AutomationAction): AutomationActionOutcome {
                    performCalls++
                    return AutomationActionOutcome(AutomationRunStatus.SUCCEEDED, "OK")
                }
            }
        )
        val outcome = withContext(AutomationExecutionMarker(depth = 1, originRuleId = "origin")) {
            coordinator.run(AutomationWorkReference("r1", "inst", 1, now))
        }
        assertEquals(AutomationJobDisposition.SKIPPED, outcome.disposition)
        assertEquals("LOOP_REENTRANCY_BLOCKED", outcome.reasonCode)
        assertEquals(0, performCalls)
    }
}
