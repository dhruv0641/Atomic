package com.friday.assistant.core.automation

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AutomationRulePolicyTest {
    private fun rule(trigger: AutomationTrigger = AutomationTrigger.Manual) =
        AutomationRule(title = "Morning routine", trigger = trigger,
            actions = listOf(AutomationAction("device_diagnostics")))

    @Test fun versionedRulesRoundTripEveryTriggerAndPersistTimeZoneDefaults() {
        val json = Json { encodeDefaults = true }
        val triggers = listOf(AutomationTrigger.Manual, AutomationTrigger.Schedule(450, zoneId = "Asia/Kolkata"),
            AutomationTrigger.BatteryBelow(), AutomationTrigger.WifiConnected("Home"),
            AutomationTrigger.BluetoothConnected("AA:BB:CC:DD:EE:FF"), AutomationTrigger.CalendarBefore(),
            AutomationTrigger.DownloadedPdf("content://com.android.externalstorage.documents/tree/primary%3ADocuments"),
            AutomationTrigger.VoicePhrase("Good night Friday"))
        triggers.forEach { trigger ->
            val original = rule(trigger).copy(quietHours = AutomationQuietHours(23 * 60, 7 * 60, "Asia/Kolkata"),
                conditions = AutomationConditions(charging = true, unmeteredNetwork = true),
                permissions = setOf("android.permission.POST_NOTIFICATIONS"))
            assertTrue(AutomationRulePolicy.validate(original).isEmpty())
            val encoded = json.encodeToString(original)
            assertEquals(original, json.decodeFromString<AutomationRule>(encoded))
            assertTrue(encoded.contains("Asia/Kolkata"))
            assertFalse(original.enabled)
        }
    }

    @Test fun invalidSchedulesLimitsPermissionsAndExpirationAreRejected() {
        listOf(rule(AutomationTrigger.Schedule(1440)), rule(AutomationTrigger.Schedule(0, emptySet())),
            rule(AutomationTrigger.Schedule(0, zoneId = "Invalid/Zone")),
            rule().copy(actions = emptyList()), rule().copy(cooldownMs = 100),
            rule().copy(maxExecutions = 0), rule().copy(expiresAtMs = 1),
            rule().copy(permissions = setOf("UNDECLARED_ACCESS")),
            rule().copy(quietHours = AutomationQuietHours(10, 10)))
            .forEach { assertFalse(AutomationRulePolicy.validate(it, nowMs = 2).isEmpty()) }
    }

    @Test fun nestedCredentialArgumentsCannotBePersisted() {
        listOf("password", "access_token", "apiKey", "private_key", "Authorization").forEach { key ->
            val unsafe = rule().copy(actions = listOf(AutomationAction("example_tool", buildJsonObject {
                put("nested", buildJsonObject { put(key, "fixture-only") })
            })))
            assertFalse(AutomationRulePolicy.validate(unsafe).isEmpty())
        }
        val allowed = rule().copy(actions = listOf(AutomationAction("set_torch", buildJsonObject { put("enabled", false) })))
        assertTrue(AutomationRulePolicy.validate(allowed).isEmpty())
    }

    @Test fun excessiveDepthAndArgumentSizeAreRejectedBeforeSerialization() {
        var nested: JsonElement = JsonPrimitive("fixture")
        repeat(500) { nested = JsonObject(mapOf("nested" to nested)) }
        assertFalse(AutomationRulePolicy.validate(rule().copy(actions =
            listOf(AutomationAction("example_tool", nested.jsonObject)))).isEmpty())
        assertFalse(AutomationRulePolicy.validate(rule().copy(actions =
            listOf(AutomationAction("example_tool", buildJsonObject { put("text", "x".repeat(10_000)) })))).isEmpty())
    }

    @Test fun localTreeAndContextTriggersRejectRemoteOrContradictoryInputs() {
        listOf(rule(AutomationTrigger.DownloadedPdf("https://example.invalid/files")),
            rule(AutomationTrigger.DownloadedPdf("content://cloud.example/tree/documents")),
            rule(AutomationTrigger.BatteryBelow(20)).copy(conditions = AutomationConditions(batteryAtLeast = 80)),
            rule(AutomationTrigger.BluetoothConnected("not-a-device")),
            rule(AutomationTrigger.VoicePhrase("123456")),
            rule(AutomationTrigger.WifiConnected("x".repeat(33))))
            .forEach { assertFalse(AutomationRulePolicy.validate(it).isEmpty()) }
    }
}
