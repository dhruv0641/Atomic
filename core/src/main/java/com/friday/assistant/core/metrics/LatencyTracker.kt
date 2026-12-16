package com.friday.assistant.core.metrics

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil

enum class LatencyStage {
    WAKE_TO_LISTENING,
    END_OF_SPEECH_TO_LOCAL_ACTION,
    END_OF_SPEECH_TO_FIRST_CLOUD_AUDIO,
    SCREEN_AUTOMATION_ACK
}

data class LatencySummary(
    val stage: LatencyStage,
    val count: Int,
    val p50Ms: Long,
    val p95Ms: Long
)

@Singleton
class LatencyTracker @Inject constructor() {

    private val samples = ConcurrentHashMap<LatencyStage, MutableList<Long>>()

    fun record(stage: LatencyStage, durationMs: Long) {
        if (durationMs < 0) return
        val list = samples.getOrPut(stage) { mutableListOf() }
        synchronized(list) {
            list.add(durationMs)
            if (list.size > MAX_SAMPLES_PER_STAGE) {
                list.removeAt(0)
            }
        }
    }

    fun summary(stage: LatencyStage): LatencySummary? {
        val list = samples[stage] ?: return null
        val snapshot = synchronized(list) { list.toList() }
        return computeSummary(stage, snapshot)
    }

    fun allSummaries(): List<LatencySummary> =
        LatencyStage.entries.mapNotNull { summary(it) }

    companion object {
        private const val MAX_SAMPLES_PER_STAGE = 500

        fun computeSummary(stage: LatencyStage, values: List<Long>): LatencySummary? {
            if (values.isEmpty()) return null
            val sorted = values.sorted()
            return LatencySummary(
                stage = stage,
                count = sorted.size,
                p50Ms = percentile(sorted, 0.50),
                p95Ms = percentile(sorted, 0.95)
            )
        }

        private fun percentile(sorted: List<Long>, p: Double): Long {
            val index = (ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
            return sorted[index]
        }
    }
}
