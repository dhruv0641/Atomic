package com.friday.assistant.core.audio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class AudioSessionManagerTest {

    @Test
    fun monotonicIdsAndSingleOwnerPreemption() = runTest {
        val manager = AudioSessionManager { 1_000L }
        val revokedIds = mutableListOf<Long>()

        val lease1 = manager.acquire(AudioClientRole.WAKE_WORD, "wake") { id ->
            revokedIds += id
            manager.release(id)
        }
        assertEquals(1L, lease1.sessionId)
        assertTrue(manager.isLeaseActive(lease1.sessionId))

        val lease2 = manager.acquire(AudioClientRole.ASR_CAPTURE, "asr") { id ->
            revokedIds += id
            manager.release(id)
        }
        assertEquals(2L, lease2.sessionId)
        assertFalse(manager.isLeaseActive(lease1.sessionId))
        assertTrue(manager.isLeaseActive(lease2.sessionId))
        assertEquals(listOf(1L), revokedIds)

        manager.release(lease2.sessionId)
        manager.release(lease2.sessionId) // idempotent
        assertNull(manager.currentLeaseId())
        assertEquals(2L, manager.diagnostics.value.totalAcquired)
        assertEquals(1L, manager.diagnostics.value.totalPreemptions)
    }

    @Test
    fun hungRevokeTimesOutWithoutDeadlockAndTracksTelemetry() = runTest {
        val manager = AudioSessionManager { 2_000L }
        val stuckLease = manager.acquire(AudioClientRole.WAKE_WORD, "hung-wake") {
            // Simulate a blocked native stop that fails to release
            delay(5_000L)
        }
        assertTrue(manager.isLeaseActive(stuckLease.sessionId))

        val nextLease = manager.acquire(
            role = AudioClientRole.ASR_CAPTURE,
            ownerTag = "asr",
            shutdownTimeoutMs = 150L
        ) { id -> manager.release(id) }

        assertFalse(manager.isLeaseActive(stuckLease.sessionId))
        assertTrue(manager.isLeaseActive(nextLease.sessionId))
        assertEquals(1L, manager.diagnostics.value.totalShutdownTimeouts)
        manager.release(nextLease.sessionId)
    }

    @Test
    fun rapidPreemptionAndReleaseStress100CyclesCompletesCleanly() = runTest {
        val manager = AudioSessionManager { System.nanoTime() / 1_000_000L }
        val revocations = AtomicInteger(0)

        repeat(100) { idx ->
            val role = if (idx % 2 == 0) AudioClientRole.WAKE_WORD else AudioClientRole.ASR_CAPTURE
            val released = CompletableDeferred<Unit>()
            val lease = manager.acquire(role, "cycle-$idx", shutdownTimeoutMs = 500L) { id ->
                revocations.incrementAndGet()
                manager.release(id)
                released.complete(Unit)
            }
            assertTrue(manager.isLeaseActive(lease.sessionId))
            if (idx % 3 == 0) {
                manager.release(lease.sessionId)
                assertFalse(manager.isLeaseActive(lease.sessionId))
            }
        }
        manager.revokeCurrent(shutdownTimeoutMs = 500L)
        assertNull(manager.currentLeaseId())
        assertEquals(100L, manager.diagnostics.value.totalAcquired)
        assertEquals(0L, manager.diagnostics.value.totalShutdownTimeouts)
        assertTrue(revocations.get() >= 60)
    }
}
