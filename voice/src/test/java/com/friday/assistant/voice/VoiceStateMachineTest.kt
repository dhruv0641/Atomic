package com.friday.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceStateMachineTest {

    @Test
    fun monotonicTokensDropStaleTransitionsAndInvalidJumps() {
        val sm = VoiceStateMachine(VoiceStage.STANDBY)
        val s1 = sm.startNewSession("test-s1")
        val (_, t1) = sm.beginNewTurn("turn-1")

        assertTrue(sm.transition(VoiceStage.ACTIVATING, expectedSessionId = s1, expectedTurnId = t1))
        assertTrue(sm.transition(VoiceStage.LISTENING, expectedSessionId = s1, expectedTurnId = t1))
        assertEquals(VoiceState.LISTENING, sm.current.stage.toLegacyVoiceState())

        // Start newer turn and session
        val (_, t2) = sm.beginNewTurn("turn-2")
        assertTrue(t2 > t1)

        // Late callback from turn 1 must be dropped
        assertFalse(sm.transition(VoiceStage.UNDERSTANDING, expectedSessionId = s1, expectedTurnId = t1))
        assertEquals(1L, sm.current.staleEventsDropped)
        assertEquals(VoiceStage.LISTENING, sm.current.stage)

        // Invalid jump (e.g., STANDBY -> SPEAKING directly) is rejected
        assertTrue(sm.transition(VoiceStage.STANDBY))
        assertFalse(sm.transition(VoiceStage.SPEAKING))
        assertEquals(1L, sm.current.invalidTransitionsRejected)
        assertEquals(VoiceStage.STANDBY, sm.current.stage)

        // Newer session invalidates old session token
        val s2 = sm.startNewSession("test-s2")
        assertTrue(s2 > s1)
        assertFalse(sm.updatePlaybackState(PlaybackState.PLAYING_PCM, expectedSessionId = s1))
        assertEquals(2L, sm.current.staleEventsDropped)
    }

    @Test
    fun speechBargeInPreservesNonCancelableBackgroundTasks() {
        val sm = VoiceStateMachine(VoiceStage.STANDBY)
        val s1 = sm.startNewSession()
        val (_, t1) = sm.beginNewTurn()

        assertTrue(sm.transition(VoiceStage.LISTENING, expectedSessionId = s1, expectedTurnId = t1))
        assertTrue(sm.transition(VoiceStage.SPEAKING, expectedSessionId = s1, expectedTurnId = t1))

        sm.registerBackgroundTask(
            ActiveTaskSummary(turnId = t1, taskId = "tts-stream", label = "TTS reply", cancelableOnBargeIn = true)
        )
        sm.registerBackgroundTask(
            ActiveTaskSummary(turnId = t1, taskId = "file-indexing", label = "Download summary", cancelableOnBargeIn = false)
        )

        val canceled = sm.interruptSpeech("User spoke")
        assertEquals(VoiceStage.INTERRUPTING, sm.current.stage)
        assertEquals(PlaybackState.FLUSHING, sm.current.playbackState)
        assertEquals(listOf("tts-stream"), canceled.map { it.taskId })
        assertEquals(listOf("file-indexing"), sm.current.activeBackgroundTasks.map { it.taskId })

        assertTrue(sm.transition(VoiceStage.LISTENING))
        sm.completeBackgroundTask("file-indexing")
        assertTrue(sm.current.activeBackgroundTasks.isEmpty())
    }
}
