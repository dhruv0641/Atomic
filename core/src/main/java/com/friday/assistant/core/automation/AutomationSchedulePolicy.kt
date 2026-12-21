package com.friday.assistant.core.automation

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

data class AutomationWorkReference(val ruleId: String, val instanceId: String, val revision: Long,
    val plannedAtMs: Long, val eventKey: String? = null) {
    val occurrenceKey: String get() = eventKey ?: "time:$plannedAtMs"
    fun isValid(): Boolean = ruleId.matches(ID) && instanceId.matches(ID) && revision > 0 && plannedAtMs > 0 &&
        (eventKey == null || eventKey.matches(EVENT))
    companion object {
        private val ID = Regex("[A-Za-z0-9_-]{1,80}")
        private val EVENT = Regex("event:[1-9][0-9]{0,18}:[1-9][0-9]{0,18}")
    }
}

enum class AutomationTimingMode { APPROXIMATE, EXACT_WITH_BACKUP }
data class AutomationTimingPlan(val atMs: Long, val mode: AutomationTimingMode, val exactAccessMissing: Boolean)

object AutomationSchedulePolicy {
    /** Strictly future local occurrence; gaps shift forward and overlaps select the earlier offset once. */
    fun nextAt(trigger: AutomationTrigger, afterMs: Long): Long? = runCatching {
        when (trigger) {
            is AutomationTrigger.AtTime -> trigger.epochMs.takeIf { it > afterMs }
            is AutomationTrigger.Schedule -> {
                val zone = ZoneId.of(trigger.zoneId)
                val date = Instant.ofEpochMilli(afterMs).atZone(zone).toLocalDate()
                (0L..7L).firstNotNullOfOrNull { offset ->
                    val day = date.plusDays(offset)
                    if (day.dayOfWeek.value !in trigger.daysOfWeek) null else {
                        val candidate = day.atTime(LocalTime.of(trigger.minuteOfDay / 60, trigger.minuteOfDay % 60))
                            .atZone(zone).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
                        candidate.takeIf { it > afterMs }
                    }
                }
            }
            else -> null
        }
    }.getOrNull()

    fun matches(trigger: AutomationTrigger, atMs: Long): Boolean = runCatching {
        when (trigger) {
            is AutomationTrigger.AtTime -> trigger.epochMs == atMs
            is AutomationTrigger.Schedule -> {
                val zone = ZoneId.of(trigger.zoneId)
                val date = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate()
                date.dayOfWeek.value in trigger.daysOfWeek &&
                    date.atTime(LocalTime.of(trigger.minuteOfDay / 60, trigger.minuteOfDay % 60))
                        .atZone(zone).withEarlierOffsetAtOverlap().toInstant().toEpochMilli() == atMs
            }
            else -> false
        }
    }.getOrDefault(false)

    fun plan(trigger: AutomationTrigger, afterMs: Long, canUseExactAlarm: Boolean): AutomationTimingPlan? {
        val next = nextAt(trigger, afterMs) ?: return null
        val exactRequested = when (trigger) {
            is AutomationTrigger.AtTime -> trigger.exact
            is AutomationTrigger.Schedule -> trigger.exact
            else -> false
        }
        return AutomationTimingPlan(next,
            if (exactRequested && canUseExactAlarm) AutomationTimingMode.EXACT_WITH_BACKUP else AutomationTimingMode.APPROXIMATE,
            exactAccessMissing = exactRequested && !canUseExactAlarm)
    }

    fun quietAt(quiet: AutomationQuietHours?, nowMs: Long): Boolean {
        if (quiet == null) return false
        return runCatching {
            val local = Instant.ofEpochMilli(nowMs).atZone(ZoneId.of(quiet.zoneId)).toLocalTime()
            val minute = local.hour * 60 + local.minute
            if (quiet.startMinute < quiet.endMinute) minute in quiet.startMinute until quiet.endMinute
            else minute >= quiet.startMinute || minute < quiet.endMinute
        }.getOrDefault(true)
    }

    fun deliveryWindowMs(trigger: AutomationTrigger): Long =
        if (trigger is AutomationTrigger.AtTime) 24 * 3_600_000L else 3_600_000L
}
