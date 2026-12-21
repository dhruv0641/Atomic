package com.friday.assistant.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceStopPhraseTest {

    @Test
    fun recognizesEnglishAndHindiStopPhrases() {
        val positives = listOf(
            "stop",
            "Stop!",
            "  Stop Friday. ",
            "Hey Friday, stop",
            "Friday stop!",
            "cancel",
            "stop listening",
            "stop talking",
            "ruko",
            "band karo",
            "end conversation",
            "End the conversation!",
            "stop conversation",
            "goodbye",
            "bye Friday"
        )
        positives.forEach { phrase ->
            assertTrue("Expected '$phrase' to be recognized as stop", VoiceConversationController.isStopCommand(phrase))
        }
    }

    @Test
    fun ignoresNormalQueriesContainingStopAsPartOfTask() {
        val negatives = listOf(
            "set an alarm for 7 am",
            "stop the music on spotify",
            "what is the weather today",
            "stop watch start",
            "call mom",
            "hello friday"
        )
        negatives.forEach { phrase ->
            assertFalse("Did not expect '$phrase' to trigger global stop", VoiceConversationController.isStopCommand(phrase))
        }
    }

    @Test
    fun distinguishesSilenceFromRealAsrErrors() {
        assertTrue(
            VoiceConversationController.isSilenceOnlyAsrOutcome(
                AsrRecognitionOutcome(text = null, usedOnDevice = true, errorMessage = "Didn't catch any speech")
            )
        )
        assertTrue(
            VoiceConversationController.isSilenceOnlyAsrOutcome(
                AsrRecognitionOutcome(text = null, usedOnDevice = false, errorCode = 7, errorMessage = "Anything")
            )
        )
        assertFalse(
            VoiceConversationController.isSilenceOnlyAsrOutcome(
                AsrRecognitionOutcome(text = null, usedOnDevice = true, errorMessage = "Microphone permission required")
            )
        )
        assertFalse(
            VoiceConversationController.isSilenceOnlyAsrOutcome(
                AsrRecognitionOutcome(text = null, usedOnDevice = true, errorMessage = "On-device speech model is not installed for gu-IN")
            )
        )
    }

    @Test
    fun recognizesAtomicStopPhrases() {
        assertTrue(VoiceConversationController.isStopCommand("Atomic stop"))
        assertTrue(VoiceConversationController.isStopCommand("Hey Atomic, stop!"))
        assertTrue(VoiceConversationController.isStopCommand("cancel atomic"))
    }
}
