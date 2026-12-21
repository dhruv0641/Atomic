package com.friday.assistant.core.audio

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test covering 60 consecutive wake -> conversation -> stop -> wake-standby
 * microphone lease handover cycles without leaked leases or shutdown timeouts.
 */
class AudioSessionWakeStandbyCycleTest {

    @Test
    fun sixtyConsecutiveWakeToConversationToStopCyclesLeaveZeroLeakedLeases() = runBlocking {
        val manager = AudioSessionManager()
        val seenIds = mutableSetOf<Long>()

        repeat(60) { cycle ->
            // 1. Enter WAKE_STANDBY
            val wakeLease = manager.acquire(
                role = AudioClientRole.WAKE_WORD,
                ownerTag = "SherpaWake-$cycle"
            ) { id -> manager.release(id) }
            assertTrue("Cycle $cycle: wake lease id must be unique", seenIds.add(wakeLease.sessionId))
            assertTrue(manager.isLeaseActive(wakeLease.sessionId))
            assertEquals(AudioClientRole.WAKE_WORD, manager.diagnostics.value.activeRole)

            // 2. Wake detected -> ASR preempts wake
            val asrLease = manager.acquire(
                role = AudioClientRole.ASR_CAPTURE,
                ownerTag = "LiveAsr-$cycle"
            ) { id -> manager.release(id) }
            assertTrue(seenIds.add(asrLease.sessionId))
            assertFalse("Cycle $cycle: wake lease must be revoked after ASR acquire", manager.isLeaseActive(wakeLease.sessionId))
            assertEquals(AudioClientRole.ASR_CAPTURE, manager.diagnostics.value.activeRole)

            // 3. Conversation stream (live audio / barge-in) preempts ASR
            val convLease = manager.acquire(
                role = AudioClientRole.CONVERSATION_STREAM,
                ownerTag = "ConvStream-$cycle"
            ) { id -> manager.release(id) }
            assertTrue(seenIds.add(convLease.sessionId))
            assertFalse(manager.isLeaseActive(asrLease.sessionId))
            assertEquals(AudioClientRole.CONVERSATION_STREAM, manager.diagnostics.value.activeRole)

            // 4. Manual stop releases conversation mic immediately
            manager.release(convLease.sessionId)
            assertNull("Cycle $cycle: active lease must be null after stop", manager.currentLeaseId())

            // 5. Re-enter WAKE_STANDBY immediately (no restart required)
            val resumeLease = manager.acquire(
                role = AudioClientRole.WAKE_WORD,
                ownerTag = "SherpaWakeResume-$cycle"
            ) { id -> manager.release(id) }
            assertTrue(seenIds.add(resumeLease.sessionId))
            assertTrue(manager.isLeaseActive(resumeLease.sessionId))
            manager.release(resumeLease.sessionId)
        }

        val diag = manager.diagnostics.value
        assertEquals(0L, diag.totalShutdownTimeouts)
        assertNull(diag.activeSessionId)
        assertEquals(60L * 4L, diag.totalAcquired)
    }

    @Test
    fun concurrentStopAndWakeReacquireNeverLeavesDeadlockOrStaleLease() = runBlocking {
        val manager = AudioSessionManager()
        repeat(20) { cycle ->
            val conv = manager.acquire(
                role = AudioClientRole.CONVERSATION_STREAM,
                ownerTag = "Conv-$cycle"
            ) { id -> manager.release(id) }

            val stopJob = async { manager.revokeCurrent() }
            val wakeJob = async {
                manager.acquire(
                    role = AudioClientRole.WAKE_WORD,
                    ownerTag = "Wake-$cycle"
                ) { id -> manager.release(id) }
            }
            stopJob.await()
            val wakeLease = wakeJob.await()
            assertFalse(manager.isLeaseActive(conv.sessionId))
            manager.release(wakeLease.sessionId)
            assertNull(manager.currentLeaseId())
        }
        assertEquals(0L, manager.diagnostics.value.totalShutdownTimeouts)
    }
}
