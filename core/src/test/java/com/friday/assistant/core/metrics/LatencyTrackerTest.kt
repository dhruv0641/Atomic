package com.friday.assistant.core.metrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class LatencyTrackerTest {

    @Test
    fun `computes p50 and p95 accurately`() {
        val values = (1L..100L).map { it * 10L }
        val summary = LatencyTracker.computeSummary(LatencyStage.WAKE_TO_LISTENING, values)
        assertNotNull(summary)
        assertEquals(100, summary!!.count)
        assertEquals(500L, summary.p50Ms)
        assertEquals(950L, summary.p95Ms)
    }
}
