package com.friday.assistant.voice

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveAsrSessionPolicyTest {

    @Test
    fun resolveResultsTextUsesPrimaryOrFallsBackToSegmentThenPartial() {
        assertEquals(
            "turn on flashlight",
            AsrAttemptPolicy.resolveResultsText(
                bundleTexts = listOf(" turn on flashlight "),
                lastSegmentText = "turn on",
                lastPartialText = "turn"
            )
        )

        assertEquals(
            "turn on the flashlight",
            AsrAttemptPolicy.resolveResultsText(
                bundleTexts = null,
                lastSegmentText = "",
                lastPartialText = "turn on the flashlight"
            )
        )

        assertEquals(
            "call mom",
            AsrAttemptPolicy.resolveResultsText(
                bundleTexts = listOf("   "),
                lastSegmentText = "call mom",
                lastPartialText = "call"
            )
        )

        assertNull(
            AsrAttemptPolicy.resolveResultsText(
                bundleTexts = emptyList(),
                lastSegmentText = " ",
                lastPartialText = ""
            )
        )
    }

    @Test
    fun resolveErrorFallbackRecoversPartialSpeechOnNoMatchAndTimeout() {
        assertEquals(
            "open youtube",
            AsrAttemptPolicy.resolveErrorFallback(
                errorCode = SpeechRecognizer.ERROR_NO_MATCH,
                lastSegmentText = "",
                lastPartialText = "open youtube"
            )
        )
        assertEquals(
            "set alarm for 7",
            AsrAttemptPolicy.resolveErrorFallback(
                errorCode = SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                lastSegmentText = "set alarm for 7",
                lastPartialText = "set alarm"
            )
        )
        assertNull(
            AsrAttemptPolicy.resolveErrorFallback(
                errorCode = SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
                lastSegmentText = "open youtube",
                lastPartialText = "open youtube"
            )
        )
    }

    @Test
    fun mergeSegmentTextAvoidsDuplicatingPrefixOrSuffix() {
        assertEquals("turn on", AsrAttemptPolicy.mergeSegmentText("", "turn on"))
        assertEquals("turn on the flashlight", AsrAttemptPolicy.mergeSegmentText("turn on", "turn on the flashlight"))
        assertEquals("turn on the flashlight", AsrAttemptPolicy.mergeSegmentText("turn on the", "flashlight"))
    }

    @Test
    fun shouldRetryWithSystemRecognizerHandlesPrematureAndHardwareErrors() {
        val baseErrOutcome = AsrRecognitionOutcome(
            text = null,
            usedOnDevice = true,
            errorMessage = "Didn't catch any speech"
        )

        assertTrue(
            AsrAttemptPolicy.shouldRetryWithSystemRecognizer(
                usedOnDevice = true,
                cancelled = false,
                finishRequested = false,
                attempt = AsrAttemptResult(
                    outcome = baseErrOutcome,
                    errorCode = SpeechRecognizer.ERROR_NO_MATCH,
                    readyReached = false,
                    elapsedSinceStartMs = 300L
                )
            )
        )

        assertFalse(
            AsrAttemptPolicy.shouldRetryWithSystemRecognizer(
                usedOnDevice = true,
                cancelled = false,
                finishRequested = true,
                attempt = AsrAttemptResult(
                    outcome = baseErrOutcome,
                    errorCode = SpeechRecognizer.ERROR_NO_MATCH,
                    readyReached = true,
                    elapsedSinceStartMs = 900L,
                    elapsedSinceReadyMs = 250L
                )
            )
        )

        assertFalse(
            AsrAttemptPolicy.shouldRetryWithSystemRecognizer(
                usedOnDevice = true,
                cancelled = false,
                finishRequested = true,
                attempt = AsrAttemptResult(
                    outcome = baseErrOutcome,
                    errorCode = SpeechRecognizer.ERROR_NO_MATCH,
                    readyReached = false,
                    elapsedSinceStartMs = 400L
                )
            )
        )

        assertTrue(
            AsrAttemptPolicy.shouldRetryWithSystemRecognizer(
                usedOnDevice = true,
                cancelled = false,
                finishRequested = true,
                attempt = AsrAttemptResult(
                    outcome = baseErrOutcome,
                    errorCode = SpeechRecognizer.ERROR_AUDIO,
                    readyReached = true,
                    elapsedSinceStartMs = 2500L,
                    elapsedSinceReadyMs = 1800L
                )
            )
        )

        assertFalse(
            AsrAttemptPolicy.shouldRetryWithSystemRecognizer(
                usedOnDevice = true,
                cancelled = true,
                finishRequested = true,
                attempt = AsrAttemptResult(
                    outcome = baseErrOutcome,
                    errorCode = SpeechRecognizer.ERROR_NO_MATCH,
                    readyReached = false,
                    elapsedSinceStartMs = 200L
                )
            )
        )

        assertFalse(
            AsrAttemptPolicy.shouldRetryWithSystemRecognizer(
                usedOnDevice = true,
                cancelled = false,
                finishRequested = true,
                attempt = AsrAttemptResult(
                    outcome = baseErrOutcome,
                    errorCode = SpeechRecognizer.ERROR_NO_MATCH,
                    readyReached = true,
                    sawSpeechStart = false,
                    elapsedSinceStartMs = 4500L,
                    elapsedSinceReadyMs = 3800L
                )
            )
        )

        assertFalse(
            AsrAttemptPolicy.shouldRetryWithSystemRecognizer(
                usedOnDevice = true,
                cancelled = false,
                finishRequested = true,
                attempt = AsrAttemptResult(
                    outcome = baseErrOutcome,
                    errorCode = SpeechRecognizer.ERROR_NO_MATCH,
                    readyReached = true,
                    sawSpeechStart = true,
                    elapsedSinceStartMs = 560L,
                    elapsedSinceReadyMs = 420L
                )
            )
        )

        assertFalse(
            AsrAttemptPolicy.shouldRetryWithSystemRecognizer(
                usedOnDevice = true,
                cancelled = false,
                finishRequested = false,
                attempt = AsrAttemptResult(
                    outcome = baseErrOutcome,
                    errorCode = SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
                    readyReached = false
                )
            )
        )
    }

    @Test
    fun pttReleasePolicyPromotesQuickTapWithoutSpeechAndFinishesHeldOrExplicitDone() {
        assertEquals(
            VoiceConversationController.PttReleaseAction.IGNORE_NOT_ACTIVE,
            VoiceConversationController.decidePttReleaseAction(
                isPushToTalkActive = false,
                usedAsr = true,
                heldDurationMs = 100L,
                hasHeardSpeech = false,
                explicitTapDone = false
            )
        )
        assertEquals(
            VoiceConversationController.PttReleaseAction.PROMOTE_TO_TAP_TO_TALK,
            VoiceConversationController.decidePttReleaseAction(
                isPushToTalkActive = true,
                usedAsr = true,
                heldDurationMs = 120L,
                hasHeardSpeech = false,
                explicitTapDone = false
            )
        )
        assertEquals(
            VoiceConversationController.PttReleaseAction.FINISH_ASR_TURN,
            VoiceConversationController.decidePttReleaseAction(
                isPushToTalkActive = true,
                usedAsr = true,
                heldDurationMs = 120L,
                hasHeardSpeech = true,
                explicitTapDone = false
            )
        )
        assertEquals(
            VoiceConversationController.PttReleaseAction.FINISH_ASR_TURN,
            VoiceConversationController.decidePttReleaseAction(
                isPushToTalkActive = true,
                usedAsr = true,
                heldDurationMs = 900L,
                hasHeardSpeech = false,
                explicitTapDone = false
            )
        )
        assertEquals(
            VoiceConversationController.PttReleaseAction.FINISH_ASR_TURN,
            VoiceConversationController.decidePttReleaseAction(
                isPushToTalkActive = true,
                usedAsr = true,
                heldDurationMs = 50L,
                hasHeardSpeech = false,
                explicitTapDone = true
            )
        )
        assertEquals(
            VoiceConversationController.PttReleaseAction.FINISH_LIVE_AUDIO_TURN,
            VoiceConversationController.decidePttReleaseAction(
                isPushToTalkActive = true,
                usedAsr = false,
                heldDurationMs = 100L,
                hasHeardSpeech = false,
                explicitTapDone = false
            )
        )
    }
}
