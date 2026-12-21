package com.friday.assistant.core.diagnostics

import com.friday.assistant.core.logging.SecretRedactor
import java.util.UUID

/**
 * Structured correlation IDs spanning voice, orchestration, tasks, and diagnostics (P10-2).
 */
data class TraceContext(
    val traceId: String = UUID.randomUUID().toString().take(12),
    val sessionId: String? = null,
    val turnId: String? = null,
    val taskId: String? = null,
    val revision: Int = 0
) {
    fun nextRevision(): TraceContext = copy(revision = revision + 1)

    fun compactLabel(): String = buildString {
        append("trace=").append(traceId)
        sessionId?.let { append(" session=").append(it) }
        turnId?.let { append(" turn=").append(it) }
        taskId?.let { append(" task=").append(it).append("r").append(revision) }
    }
}

data class TimelineStageEvent(
    val trace: TraceContext,
    val stage: String,
    val monotonicMs: Long,
    val deltaFromPreviousMs: Long,
    val detailRedacted: String
)

/**
 * Bounded, privacy-safe, monotonic stage timeline recorder with opt-in redacted export.
 * Never records raw API keys or unredacted sensitive payloads.
 */
class StructuredTimelineRecorder(
    private val maxEvents: Int = 256,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private val events = ArrayDeque<TimelineStageEvent>(maxEvents.coerceAtLeast(1))
    private val lastTimestampByTrace = HashMap<String, Long>()

    @Synchronized
    fun record(trace: TraceContext, stage: String, detail: String = ""): TimelineStageEvent {
        val now = clockMs()
        val prev = lastTimestampByTrace[trace.traceId] ?: now
        val delta = (now - prev).coerceAtLeast(0L)
        lastTimestampByTrace[trace.traceId] = now
        val safeDetail = SecretRedactor.redact(detail).take(240)
        val event = TimelineStageEvent(
            trace = trace,
            stage = stage.trim().take(64),
            monotonicMs = now,
            deltaFromPreviousMs = delta,
            detailRedacted = safeDetail
        )
        if (events.size >= maxEvents) {
            events.removeFirst()
        }
        events.addLast(event)
        return event
    }

    @Synchronized
    fun snapshot(traceId: String? = null): List<TimelineStageEvent> =
        if (traceId == null) events.toList() else events.filter { it.trace.traceId == traceId }

    @Synchronized
    fun exportRedactedReport(optInConfirmed: Boolean, traceId: String? = null): String? {
        if (!optInConfirmed) return null
        val rows = snapshot(traceId)
        return buildString {
            appendLine("# Friday Redacted Timeline Export (${rows.size} events)")
            for (row in rows) {
                append(row.trace.compactLabel())
                append(" | ").append(row.stage)
                append(" | +").append(row.deltaFromPreviousMs).append("ms")
                if (row.detailRedacted.isNotBlank()) {
                    append(" | ").append(SecretRedactor.redact(row.detailRedacted))
                }
                appendLine()
            }
        }
    }

    @Synchronized
    fun clear() {
        events.clear()
        lastTimestampByTrace.clear()
    }
}
