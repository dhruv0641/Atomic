package com.friday.assistant.core.automation

data class AutomationCalendarOccurrence(val id: Long, val beginMs: Long, val endMs: Long)

object AutomationContextPolicy {
    fun calendarToken(entries: List<AutomationCalendarOccurrence>, trigger: AutomationTrigger.CalendarBefore, nowMs: Long): String? {
        val valid = entries.take(100).filter { it.id > 0 && it.beginMs > 0 && it.endMs > it.beginMs }
        val lead = trigger.leadMinutes * 60_000L
        for (event in valid.sortedBy { it.beginMs }) {
            val due = event.beginMs - lead
            if (due > nowMs || nowMs - due > 15 * 60_000L || event.endMs <= nowMs) continue
            val conflict = valid.firstOrNull { it.id != event.id && it.beginMs < event.endMs && it.endMs > event.beginMs }
            if (trigger.conflictsOnly && conflict == null) continue
            return "calendar:${event.id}:${event.beginMs}:${if (trigger.conflictsOnly) conflict!!.id else 0}"
        }
        return null
    }
}
