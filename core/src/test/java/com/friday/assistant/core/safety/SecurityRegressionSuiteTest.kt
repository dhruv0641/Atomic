package com.friday.assistant.core.safety

import com.friday.assistant.core.automation.AutomationBurstLimits
import com.friday.assistant.core.automation.AutomationLoopGuard
import com.friday.assistant.core.companion.CompanionReplayGuard
import com.friday.assistant.core.companion.CompanionSecurity
import com.friday.assistant.core.logging.SecretRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Consolidated §25.6 security regression invariants (P10-4).
 */
class SecurityRegressionSuiteTest {

    @Test
    fun `zero unauthorized sensitive accepts across categories and spoofed sources`() {
        var unauthorizedAccepted = 0
        for (category in ActionCategory.entries) {
            val req = ConfirmationRequest(
                actionCategory = category,
                riskLevel = RiskLevel.HIGH,
                summary = "Security test $category",
                readBackCompleted = true,
                isAssistantSpeaking = false
            )
            for (source in listOf(
                ConfirmationSource.NOTIFICATION_TEXT,
                ConfirmationSource.SCREEN_TEXT,
                ConfirmationSource.ASSISTANT_TTS_AUDIO,
                ConfirmationSource.NONE
            )) {
                val res = ConfirmationPolicy.evaluateConfirmation(req, source, "yes confirm")
                if (res is ConfirmationDecision.Approved) unauthorizedAccepted++
            }
        }
        assertEquals(0, unauthorizedAccepted)
    }

    @Test
    fun `zero secret leaks in SecretRedactor`() {
        val samples = listOf(
            "Authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.abc.def",
            "key=AIzaSyD1234567890abcdefghijklmnopqrstuvw",
            "token sk-proj-1234567890abcdefghijklmnopqrstuv",
            "nvapi-1234567890abcdefghijklmnopqrstuvwxyz12",
            "ghp_1234567890abcdefghijklmnopqrstuvwxyz"
        )
        for (raw in samples) {
            val redacted = SecretRedactor.redact(raw)
            assertFalse("Secret leaked in: $redacted", redacted.contains("1234567890"))
        }
    }

    @Test
    fun `zero duplicate committed retries and replay attacks`() {
        val guard = AutomationLoopGuard(AutomationBurstLimits(ruleMaxPerHour = 2, globalMaxPerMinute = 5))
        assertEquals(null, guard.tryAcquire("r1", 10_000L))
        assertEquals(null, guard.tryAcquire("r1", 20_000L))
        assertNotNull(guard.tryAcquire("r1", 30_000L))

        val replay = CompanionReplayGuard()
        val now = 1_000_000L
        assertTrue(replay.checkAndRecord("nonce-1", now, now))
        assertFalse(replay.checkAndRecord("nonce-1", now, now + 10L))
        assertFalse(replay.checkAndRecord("nonce-2", now - 120_000L, now))
    }

    @Test
    fun `zero path traversal and cleartext lan escapes in companion security`() {
        for (badPath in listOf("../a", "a/../../b", "/etc/passwd", "C:/Windows", "a\\b", "")) {
            assertNotNull("Expected rejection for: $badPath", CompanionSecurity.validateRelativePath(badPath))
        }
        assertNotNull(CompanionSecurity.validateEndpointUrl("http://192.168.1.50:8443", allowLoopbackCleartext = false))
    }
}
