package com.friday.assistant.core.automation

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AutomationWorkflowParserTest {
    private val zone = "Asia/Kolkata"
    private val now = LocalDate.of(2026, 6, 1).atTime(6, 0).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()

    @Test fun parsesMorningBriefingAndDisabledDraftWithDigest() {
        val result = AutomationWorkflowParser.parse(
            "Every weekday at 7:30 am give me a morning briefing exact quiet hours 22:00 to 07:00 cooldown 30 min max 20 times",
            nowMs = now,
            zoneId = zone
        )
        val preview = (result as AutomationParseResult.Preview).preview
        assertTrue(preview.canSave)
        assertFalse(preview.draft.enabled)
        assertEquals(0L, preview.draft.revision)
        val trigger = preview.draft.trigger as AutomationTrigger.Schedule
        assertEquals(7 * 60 + 30, trigger.minuteOfDay)
        assertEquals((1..5).toSet(), trigger.daysOfWeek)
        assertTrue(trigger.exact)
        assertEquals("deliver_briefing", preview.draft.actions.single().capability)
        assertEquals(JsonPrimitive("morning"), preview.draft.actions.single().arguments["kind"])
        assertEquals(30 * 60_000L, preview.draft.cooldownMs)
        assertEquals(20, preview.draft.maxExecutions)
        assertEquals(22 * 60, preview.draft.quietHours?.startMinute)
        assertEquals(7 * 60, preview.draft.quietHours?.endMinute)
        assertTrue(preview.warnings.any { it.contains("Exact timing") })
        assertEquals(64, preview.confirmationDigest.length)
    }

    @Test fun parsesBatteryWifiBluetoothCalendarPdfAndVoiceTriggers() {
        val battery = (AutomationWorkflowParser.parse("When battery is below 20% remind me to charge phone", now, zone)
            as AutomationParseResult.Preview).preview
        assertTrue(battery.canSave)
        assertEquals(20, (battery.draft.trigger as AutomationTrigger.BatteryBelow).percent)

        val wifi = (AutomationWorkflowParser.parse("When connected to Wi-Fi Office remind me to mute phone", now, zone)
            as AutomationParseResult.Preview).preview
        assertTrue(wifi.canSave)
        assertEquals("Office", (wifi.draft.trigger as AutomationTrigger.WifiConnected).networkName)
        assertTrue(wifi.warnings.any { it.contains("foreground") })

        val bt = (AutomationWorkflowParser.parse("When Bluetooth AA:BB:CC:DD:EE:FF connects remind me to start music", now, zone)
            as AutomationParseResult.Preview).preview
        assertTrue(bt.canSave)
        assertEquals("AA:BB:CC:DD:EE:FF", (bt.draft.trigger as AutomationTrigger.BluetoothConnected).deviceAddress)

        val cal = (AutomationWorkflowParser.parse("15 minutes before a calendar conflict remind me to check my schedule", now, zone)
            as AutomationParseResult.Preview).preview
        assertTrue(cal.canSave)
        assertEquals(AutomationTrigger.CalendarBefore(15, conflictsOnly = true), cal.draft.trigger)

        val pdf = (AutomationWorkflowParser.parse("When a PDF is downloaded remind me to review it", now, zone)
            as AutomationParseResult.Preview).preview
        assertTrue(pdf.canSave)
        assertTrue(pdf.requiresFolderPicker)
        assertTrue(pdf.warnings.any { it.contains("folder") })

        val voice = (AutomationWorkflowParser.parse("When I say Good night, Friday remind me to plug in my phone", now, zone)
            as AutomationParseResult.Preview).preview
        assertTrue(voice.canSave)
        assertEquals("Good night, Friday", (voice.draft.trigger as AutomationTrigger.VoicePhrase).phrase)
    }

    @Test fun rejectsUnparseableOrCredentialBearingInputs() {
        assertTrue(AutomationWorkflowParser.parse("", now, zone) is AutomationParseResult.Unparsed)
        assertTrue(AutomationWorkflowParser.parse("do something cool", now, zone) is AutomationParseResult.Unparsed)
        val secret = AutomationWorkflowParser.parse(
            "Every day at 9:00 remind me sk-proj-1234567890abcdefghijklmnop",
            now,
            zone
        )
        val preview = (secret as AutomationParseResult.Preview).preview
        assertFalse(preview.canSave)
        assertTrue(preview.validationErrors.isNotEmpty())
    }

    @Test fun changingDraftChangesConfirmationDigest() {
        val a = (AutomationWorkflowParser.parse("Every day at 8:00 remind me to stretch", now, zone)
            as AutomationParseResult.Preview).preview
        val b = (AutomationWorkflowParser.parse("Every day at 8:05 remind me to stretch", now, zone)
            as AutomationParseResult.Preview).preview
        assertNotEquals(a.confirmationDigest, b.confirmationDigest)
    }
}
