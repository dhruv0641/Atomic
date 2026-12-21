package com.friday.assistant.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StructuredTimelineRecorderTest {

    @Test
    fun `records monotonic deltas, redacts secrets, enforces opt-in export, and bounds capacity`() {
        var now = 1_000L
        val recorder = StructuredTimelineRecorder(maxEvents = 3) { now }
        val trace = TraceContext(traceId = "abc123", sessionId = "s1", turnId = "t1", taskId = "k1", revision = 1)

        recorder.record(trace, "wake", "detected")
        now = 1_120L
        recorder.record(trace, "asr_final", "token=sk-1234567890abcdefghijklmnop")
        now = 1_250L
        recorder.record(trace.nextRevision(), "verify", "ok")

        assertNull("Export must require explicit opt-in", recorder.exportRedactedReport(optInConfirmed = false))
        val exported = recorder.exportRedactedReport(optInConfirmed = true)!!
        assertFalse("Secret must be redacted", exported.contains("sk-1234567890"))
        assertTrue(exported.contains("+120ms"))
        assertTrue(exported.contains("+130ms"))
        assertTrue(exported.contains("task=k1r2"))

        now = 1_300L
        recorder.record(trace, "done", "complete")
        assertEquals(3, recorder.snapshot().size)
        assertEquals("asr_final", recorder.snapshot().first().stage)
    }
}
