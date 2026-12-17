package com.friday.assistant.core.audio

import kotlin.math.sqrt

/** Bounded gain for quiet speech; avoids boosting very low-level background noise. */
class SpeechInputGain {
    private var gain = 1f

    fun gainForRms(rms: Double): Float {
        val target = if (rms < 0.00015) 1f else (0.06 / rms).toFloat().coerceIn(1f, 6f)
        val alpha = if (target < gain) 0.8f else 0.2f
        gain += (target - gain) * alpha
        return gain
    }

    fun apply(samples: FloatArray) {
        if (samples.isEmpty()) return
        val rms = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)
        val scale = gainForRms(rms)
        for (index in samples.indices) samples[index] = (samples[index] * scale).coerceIn(-1f, 1f)
    }
}
