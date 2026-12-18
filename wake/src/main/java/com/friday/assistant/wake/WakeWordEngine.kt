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
    suspend fun startIfPermitted(
        keyword: String,
        sensitivity: Float,
        numThreads: Int = 1,
        canStart: () -> Boolean
    ) {
        if (canStart()) start(keyword, sensitivity, numThreads)
    }
    suspend fun stop()
    fun drainPreRollPcm16(maxSamples: Int = 7_200): ShortArray = ShortArray(0)
}
