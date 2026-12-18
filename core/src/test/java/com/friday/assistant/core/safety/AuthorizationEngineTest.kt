package com.friday.assistant.core.safety

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthorizationEngineTest {

    @Test
    fun `canonical args digest ignores key ordering`() {
        val a = buildJsonObject {
            put("recipient_query", "Alice")
            put("message", "Hello there")
        }
        val b = buildJsonObject {
            put("message", "Hello there")
            put("recipient_query", "Alice")
        }
        val c = buildJsonObject {
            put("recipient_query", "Bob")
            put("message", "Hello there")
        }
        assertEquals(AuthorizationEngine.computeArgsDigest(a), AuthorizationEngine.computeArgsDigest(b))
        assertNotEquals(AuthorizationEngine.computeArgsDigest(a), AuthorizationEngine.computeArgsDigest(c))
    }

    @Test
    fun `target swap, revision bump, TTL expiry, and emergency stop invalidate token`() = runTest {
        val engine = AuthorizationEngine()
        val argsAlice = buildJsonObject {
            put("recipient_query", "Alice")
            put("message", "Meet at 5")
        }
        val binding = engine.createBinding(
            taskId = "task-1",
            taskRevision = 1L,
            stepId = "step_1",
            capabilityId = "send_sms",
            actionCategory = ActionCategory.SEND_MESSAGE,
            riskLevel = RiskLevel.HIGH,
            args = argsAlice,
            summary = "Send SMS to Alice",
            ttlMs = 10_000L,
            nowMs = 1_000L
        )
        val decision = engine.authorize(
            binding = binding,
            source = ConfirmationSource.ON_SCREEN_BUTTON,
            readBackCompleted = true,
            isAssistantSpeaking = false,
            nowMs = 2_000L
        )
        assertTrue(decision is AuthorizationDecision.Approved)
        val token = (decision as AuthorizationDecision.Approved).token

        // Exact binding passes before expiry
        assertTrue(engine.validateBeforeExecute(binding, token, nowMs = 3_000L) is AuthorizationDecision.Approved)

        // Swapped recipient binding fails
        val swappedBinding = engine.createBinding(
            taskId = "task-1",
            taskRevision = 1L,
            stepId = "step_1",
            capabilityId = "send_sms",
            actionCategory = ActionCategory.SEND_MESSAGE,
            riskLevel = RiskLevel.HIGH,
            args = buildJsonObject {
                put("recipient_query", "Eve")
                put("message", "Meet at 5")
            },
            summary = "Send SMS to Eve",
            nowMs = 2_000L
        )
        val swapCheck = engine.validateBeforeExecute(swappedBinding, token, nowMs = 3_000L)
        assertTrue(swapCheck is AuthorizationDecision.Rejected)

        // Revision bump invalidates prior token
        val removed = engine.invalidateForTaskRevision("task-1", 2L)
        assertEquals(1, removed)
        assertTrue(engine.validateBeforeExecute(binding, token, nowMs = 3_000L) is AuthorizationDecision.Rejected)

        // TTL expiry check
        val freshDecision = engine.authorize(
            binding = binding,
            source = ConfirmationSource.USER_VOICE_AFTER_READBACK,
            readBackCompleted = true,
            isAssistantSpeaking = false,
            spokenPhrase = "yes",
            nowMs = 2_500L
        ) as AuthorizationDecision.Approved
        assertTrue(engine.validateBeforeExecute(binding, freshDecision.token, nowMs = 15_000L) is AuthorizationDecision.Rejected)

        // Emergency stop clears all active tokens & blocks new ones until reset
        val activeDecision = engine.authorize(
            binding = binding,
            source = ConfirmationSource.ON_SCREEN_BUTTON,
            readBackCompleted = true,
            isAssistantSpeaking = false,
            nowMs = 3_000L
        ) as AuthorizationDecision.Approved
        assertEquals(1, engine.emergencyStopInvalidateAll())
        assertTrue(engine.validateBeforeExecute(binding, activeDecision.token, nowMs = 3_100L) is AuthorizationDecision.Rejected)
        assertTrue(
            engine.authorize(
                binding = binding,
                source = ConfirmationSource.ON_SCREEN_BUTTON,
                readBackCompleted = true,
                isAssistantSpeaking = false,
                nowMs = 3_200L
            ) is AuthorizationDecision.Rejected
        )

        engine.resetEmergencyStop()
        assertTrue(
            engine.authorize(
                binding = binding,
                source = ConfirmationSource.ON_SCREEN_BUTTON,
                readBackCompleted = true,
                isAssistantSpeaking = false,
                nowMs = 3_300L
            ) is AuthorizationDecision.Approved
        )
    }

    @Test
    fun `biometric requirement fails closed when unavailable and succeeds when verified`() = runTest {
        val engine = AuthorizationEngine(NoOpBiometricAuthorizer)
        val binding = engine.createBinding(
            taskId = "task-bio",
            taskRevision = 1L,
            stepId = "step_1",
            capabilityId = "forget_memory",
            actionCategory = ActionCategory.DELETE,
            riskLevel = RiskLevel.HIGH,
            args = buildJsonObject { put("query", "all") },
            summary = "Forget all memories",
            requiresBiometric = true,
            nowMs = 1_000L
        )

        val denied = engine.authorize(
            binding = binding,
            source = ConfirmationSource.ON_SCREEN_BUTTON,
            readBackCompleted = true,
            isAssistantSpeaking = false,
            nowMs = 1_100L
        )
        assertTrue(denied is AuthorizationDecision.Rejected)

        engine.registerBiometricAuthorizer(object : BiometricAuthorizer {
            override fun isAvailable(): Boolean = true
            override suspend fun authenticate(title: String, subtitle: String): BiometricAuthOutcome =
                BiometricAuthOutcome.Succeeded
        })
        val approved = engine.authorize(
            binding = binding,
            source = ConfirmationSource.ON_SCREEN_BUTTON,
            readBackCompleted = true,
            isAssistantSpeaking = false,
            nowMs = 1_200L
        )
        assertTrue(approved is AuthorizationDecision.Approved)
        assertTrue((approved as AuthorizationDecision.Approved).token.biometricVerified)
    }
}
