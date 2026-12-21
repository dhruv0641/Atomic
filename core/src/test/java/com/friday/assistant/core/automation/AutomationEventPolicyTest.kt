package com.friday.assistant.core.automation

import org.junit.Assert.*
import org.junit.Test

class AutomationEventPolicyTest {
    private fun rule() = AutomationRule(id = "rule", title = "Battery", trigger = AutomationTrigger.BatteryBelow(),
        actions = listOf(AutomationAction("notify_reminder")), enabled = true, instanceId = "instance",
        revision = 2, createdAtMs = 10, updatedAtMs = 20)

    @Test fun edgesRearmAfterDisconnectAndSuppressRepeatedSnapshots() {
        val original = rule()
        val (cursor, ref) = AutomationEventPolicy.transition(original, "low", 100, 0)!!
        assertNotNull(ref)
        assertEquals("event:2:1", ref!!.occurrenceKey)
        val low = original.copy(eventCursor = cursor)
        assertNull(AutomationEventPolicy.transition(low, "low", 200, 0))
        assertTrue(AutomationEventPolicy.pendingMatches(low, ref))
        val (clear, noRef) = AutomationEventPolicy.transition(low, null, 300, 0)!!
        assertNull(noRef)
        assertFalse(AutomationEventPolicy.pendingMatches(low.copy(eventCursor = clear), ref))
        val (_, next) = AutomationEventPolicy.transition(original.copy(eventCursor = clear), "low", 400, 0)!!
        assertEquals("event:2:2", next!!.occurrenceKey)
    }

    @Test fun privateResumeEstablishesBaselineWithoutReplayingGapEvents() {
        val original = rule().copy(eventCursor = AutomationEventCursor(null, 100))
        val (cursor, pending) = AutomationEventPolicy.transition(original, "low", 300, 200)!!
        assertNull(pending)
        assertNull(cursor.pendingAtMs)
        assertNull(AutomationEventPolicy.transition(original.copy(eventCursor = cursor), "low", 400, 200))
        val createdAfterResume = rule().copy(createdAtMs = 250, updatedAtMs = 260)
        assertNotNull(AutomationEventPolicy.transition(createdAfterResume, "low", 300, 200)!!.second)
        val voiceRule = rule().copy(trigger = AutomationTrigger.VoicePhrase("Good night, Friday"),
            createdAtMs = 10, updatedAtMs = 20, eventCursor = AutomationEventCursor())
        val (voiceCursor, voiceRef) = AutomationEventPolicy.transition(voiceRule, "voice:abc", 300, 200)!!
        assertNotNull(voiceRef)
        assertTrue(AutomationEventPolicy.pendingMatches(voiceRule.copy(eventCursor = voiceCursor), voiceRef!!))
    }

    @Test fun malformedTokensClockRollbackAndSequenceOverflowFailClosed() {
        val original = rule().copy(eventCursor = AutomationEventCursor(null, 200, 1))
        assertNull(AutomationEventPolicy.transition(original, "low", 199, 0))
        assertNull(AutomationEventPolicy.transition(original, "content://private/document", 300, 0))
        assertNull(AutomationEventPolicy.transition(original.copy(eventCursor = AutomationEventCursor(sequence = Long.MAX_VALUE)),
            "low", 300, 0))
        assertNull(AutomationEventPolicy.transition(original.copy(trigger = AutomationTrigger.AtTime(1000)), "low", 300, 0))
        assertFalse(AutomationWorkReference("rule", "instance", 2, 300, "send:sms").isValid())
    }

    @Test fun namedVoiceRoutineRequiresWholeUtteranceAcrossCasePunctuationAndUnicode() {
        assertTrue(AutomationEventPolicy.phraseMatches("Good night, Friday", "GOOD NIGHT FRIDAY!"))
        assertFalse(AutomationEventPolicy.phraseMatches("Good night Friday", "Don't run good night Friday"))
        assertFalse(AutomationEventPolicy.phraseMatches("Good night Friday", "good night Friday and send a message"))
        assertTrue(AutomationEventPolicy.phraseMatches("શુભ રાત્રી ફ્રાઇડે", "શુભ રાત્રી ફ્રાઇડે"))
    }

    @Test fun upcomingMeetingLeadTimeAndConflictOverlapAreBounded() {
        val now = 1_000_000L
        val meeting = AutomationCalendarOccurrence(1, now + 10 * 60_000, now + 70 * 60_000)
        val overlap = AutomationCalendarOccurrence(2, now + 30 * 60_000, now + 80 * 60_000)
        assertEquals("calendar:1:${meeting.beginMs}:0", AutomationContextPolicy.calendarToken(listOf(meeting),
            AutomationTrigger.CalendarBefore(15), now))
        assertNull(AutomationContextPolicy.calendarToken(listOf(meeting), AutomationTrigger.CalendarBefore(5), now))
        assertNull(AutomationContextPolicy.calendarToken(listOf(meeting), AutomationTrigger.CalendarBefore(15, true), now))
        assertEquals("calendar:1:${meeting.beginMs}:2", AutomationContextPolicy.calendarToken(listOf(meeting, overlap),
            AutomationTrigger.CalendarBefore(15, true), now))
        val adjacent = overlap.copy(beginMs = meeting.endMs)
        assertNull(AutomationContextPolicy.calendarToken(listOf(meeting, adjacent), AutomationTrigger.CalendarBefore(15, true), now))
    }

    @Test fun expiredOrInvalidCalendarRowsDoNotGenerateEvents() {
        val now = 2_000_000L
        val past = AutomationCalendarOccurrence(1, now - 3_600_000, now - 1000)
        assertNull(AutomationContextPolicy.calendarToken(listOf(past, past.copy(id = -1)),
            AutomationTrigger.CalendarBefore(), now))
    }
}
