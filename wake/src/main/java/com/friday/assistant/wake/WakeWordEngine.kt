package com.friday.assistant.wake

import kotlinx.coroutines.flow.Flow

data class WakeDetectionEvent(
    val keyword: String,
    val confidence: Float,
    val detectedAtElapsedMs: Long
)

interface WakeWordEngine {
    val detections: Flow<WakeDetectionEvent>
    suspend fun start(keyword: String, sensitivity: Float, numThreads: Int = 1)
    suspend fun stop()
}
