package com.friday.assistant.core.safety

import org.junit.Assert.assertTrue
import org.junit.Test

class ConfirmationPolicyTest {

    private val callRequest = ConfirmationRequest(
        actionCategory = ActionCategory.CALL,
        riskLevel = RiskLevel.HIGH,
        summary = "Call Mom",
        readBackCompleted = true,
        isAssistantSpeaking = false
    )

    @Test
    fun `assistant TTS audio never counts as confirmation`() {
        val decision = ConfirmationPolicy.evaluateConfirmation(
            request = callRequest,
            source = ConfirmationSource.ASSISTANT_TTS_AUDIO,
            spokenPhrase = "yes"
        )
        assertTrue(decision is ConfirmationDecision.Rejected)
    }

    @Test
    fun `notification text never counts as confirmation`() {
        val decision = ConfirmationPolicy.evaluateConfirmation(
            request = callRequest,
            source = ConfirmationSource.NOTIFICATION_TEXT,
            spokenPhrase = "yes"
        )
        assertTrue(decision is ConfirmationDecision.Rejected)
    }

    @Test
    fun `screen text never counts as confirmation`() {
        val decision = ConfirmationPolicy.evaluateConfirmation(
            request = callRequest,
            source = ConfirmationSource.SCREEN_TEXT,
            spokenPhrase = "yes"
        )
        assertTrue(decision is ConfirmationDecision.Rejected)
    }

    @Test
    fun `voice confirmation requires completed read-back and non-speaking assistant`() {
        val beforeReadBack = callRequest.copy(readBackCompleted = false)
        assertTrue(
            ConfirmationPolicy.evaluateConfirmation(
                request = beforeReadBack,
                source = ConfirmationSource.USER_VOICE_AFTER_READBACK,
                spokenPhrase = "yes"
            ) is ConfirmationDecision.Rejected
        )

        val whileSpeaking = callRequest.copy(isAssistantSpeaking = true)
        assertTrue(
            ConfirmationPolicy.evaluateConfirmation(
                request = whileSpeaking,
                source = ConfirmationSource.USER_VOICE_AFTER_READBACK,
                spokenPhrase = "yes"
            ) is ConfirmationDecision.Rejected
        )

        assertTrue(
            ConfirmationPolicy.evaluateConfirmation(
                request = callRequest,
                source = ConfirmationSource.USER_VOICE_AFTER_READBACK,
                spokenPhrase = "yes"
            ) is ConfirmationDecision.Approved
        )
    }

    @Test
    fun `on-screen button always approves explicit request`() {
        assertTrue(
            ConfirmationPolicy.evaluateConfirmation(
                request = callRequest,
                source = ConfirmationSource.ON_SCREEN_BUTTON
            ) is ConfirmationDecision.Approved
        )
    }
}
