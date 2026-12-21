package com.friday.assistant.core.automation

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class AutomationSchedulePolicyTest {
    private fun ms(value: String) = Instant.parse(value).toEpochMilli()

    @Test fun recurringIsStrictlyFutureAndUsesStoredZoneAndWeekdays() {
        val schedule = AutomationTrigger.Schedule(8 * 60, setOf(1), "Asia/Kolkata")
        val monday = ms("2026-12-21T02:30:00Z")
        assertEquals(monday, AutomationSchedulePolicy.nextAt(schedule, monday - 1))
        assertEquals(ms("2026-12-28T02:30:00Z"), AutomationSchedulePolicy.nextAt(schedule, monday))
        assertTrue(AutomationSchedulePolicy.matches(schedule, monday))
        assertFalse(AutomationSchedulePolicy.matches(schedule, monday + 1))
    }

    @Test fun daylightSavingGapMovesForwardAndOverlapCannotFireTwice() {
        val gap = AutomationTrigger.Schedule(150, zoneId = "America/New_York")
        val shifted = ms("2026-03-08T07:30:00Z")
        assertEquals(shifted, AutomationSchedulePolicy.nextAt(gap, ms("2026-03-08T05:00:00Z")))
        assertTrue(AutomationSchedulePolicy.matches(gap, shifted))
        val overlap = AutomationTrigger.Schedule(90, zoneId = "America/New_York")
        val first = ms("2026-11-01T05:30:00Z")
        val second = ms("2026-11-01T06:30:00Z")
        assertEquals(first, AutomationSchedulePolicy.nextAt(overlap, ms("2026-11-01T04:00:00Z")))
        assertFalse(AutomationSchedulePolicy.matches(overlap, second))
        assertEquals(ms("2026-11-02T06:30:00Z"), AutomationSchedulePolicy.nextAt(overlap, first))
    }

    @Test fun exactAccessOnlyChangesDeliveryModeAndReminderNeverRepeats() {
        val reminder = AutomationTrigger.AtTime(1000, exact = true)
        assertEquals(AutomationTimingPlan(1000, AutomationTimingMode.APPROXIMATE, true),
            AutomationSchedulePolicy.plan(reminder, 999, false))
        assertEquals(AutomationTimingMode.EXACT_WITH_BACKUP,
            AutomationSchedulePolicy.plan(reminder, 999, true)!!.mode)
        assertNull(AutomationSchedulePolicy.nextAt(reminder, 1000))
        assertNull(AutomationSchedulePolicy.nextAt(AutomationTrigger.Manual, 999))
        assertFalse(AutomationRulePolicy.validate(AutomationRule(title = "Past reminder", trigger = reminder,
            actions = listOf(AutomationAction("notify_reminder"))), nowMs = 1000).isEmpty())
    }

    @Test fun quietHoursCoverMidnightAndFailClosedOnInvalidZone() {
        val quiet = AutomationQuietHours(23 * 60, 7 * 60, "UTC")
        assertTrue(AutomationSchedulePolicy.quietAt(quiet, ms("2026-12-19T23:00:00Z")))
        assertTrue(AutomationSchedulePolicy.quietAt(quiet, ms("2026-12-20T06:59:00Z")))
        assertFalse(AutomationSchedulePolicy.quietAt(quiet, ms("2026-12-20T07:00:00Z")))
        assertTrue(AutomationSchedulePolicy.quietAt(quiet.copy(zoneId = "bad"), 1000))
    }

    @Test fun malformedReferencesAndSchedulesAreRejected() {
        assertFalse(AutomationWorkReference("../rule", "instance", 1, 1).isValid())
        assertFalse(AutomationWorkReference("rule", "instance", 0, 1).isValid())
        assertFalse(AutomationWorkReference("rule", "instance", 1, -1).isValid())
        assertNull(AutomationSchedulePolicy.nextAt(AutomationTrigger.Schedule(1440), 0))
        assertNull(AutomationSchedulePolicy.nextAt(AutomationTrigger.Schedule(0, zoneId = "bad"), 0))
    }
}
