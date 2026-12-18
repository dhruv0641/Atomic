package com.friday.assistant.core.audio

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.tanh

enum class AudioInputRoute(
    val targetRms: Double,
    val maxGain: Float,
    val noiseGateFloorRms: Double
) {
    BUILT_IN_MIC(targetRms = 0.06, maxGain = 6.0f, noiseGateFloorRms = 0.00015),
    VOICE_RECOGNITION(targetRms = 0.06, maxGain = 6.0f, noiseGateFloorRms = 0.00015),
    BLUETOOTH_SCO(targetRms = 0.08, maxGain = 4.5f, noiseGateFloorRms = 0.00025),
    BLE_HEADSET(targetRms = 0.08, maxGain = 4.5f, noiseGateFloorRms = 0.00025),
    WIRED_HEADSET(targetRms = 0.06, maxGain = 4.0f, noiseGateFloorRms = 0.00015)
}

data class AudioFrameMetrics(
    val rmsDbfs: Float,
    val peakDbfs: Float,
    val noiseFloorDbfs: Float,
    val snrDb: Float,
    val appliedGain: Float,
    val clippedSamples: Int,
    val softLimitedSamples: Int
)

/**
 * Adaptive speech-aware input gain with noise-floor estimation, SNR gating, route calibration,
 * soft-knee peak limiting, and clipping telemetry.
 */
class SpeechInputGain(
    private val adaptiveNoiseFloor: Boolean = false,
    private val route: AudioInputRoute = AudioInputRoute.BUILT_IN_MIC
) {
    private var gain = 1f
    private var noiseFloorRms = route.noiseGateFloorRms
    private var framesSeen = 0L

    fun currentNoiseFloorRms(): Double = noiseFloorRms

    fun gainForRms(rms: Double): Float {
        if (adaptiveNoiseFloor) {
            updateNoiseFloor(rms)
        }
        val effectiveGate = if (adaptiveNoiseFloor) {
            max(route.noiseGateFloorRms, noiseFloorRms * 1.45)
        } else {
            route.noiseGateFloorRms
        }
        val snrDb = if (rms <= 1e-6 || noiseFloorRms <= 1e-6) {
            0.0
        } else {
            20.0 * log10(rms / noiseFloorRms)
        }
        val target = when {
            rms < effectiveGate -> 1f
            adaptiveNoiseFloor && framesSeen > ADAPTIVE_WARMUP_FRAMES && snrDb < MIN_SPEECH_SNR_DB -> 1f
            else -> (route.targetRms / rms).toFloat().coerceIn(1f, route.maxGain)
        }
        val alpha = if (target < gain) 0.8f else 0.2f
        gain += (target - gain) * alpha
        return gain
    }

    fun apply(samples: FloatArray) {
        if (samples.isEmpty()) return
        applyWithMetrics(samples)
    }

    fun applyWithMetrics(samples: FloatArray): AudioFrameMetrics {
        if (samples.isEmpty()) {
            return AudioFrameMetrics(-90f, -90f, dbfs(noiseFloorRms), 0f, gain, 0, 0)
        }
        var sumSq = 0.0
        var rawPeak = 0.0
        for (s in samples) {
            val d = s.toDouble()
            sumSq += d * d
            val absD = abs(d)
            if (absD > rawPeak) rawPeak = absD
        }
        val rms = sqrt(sumSq / samples.size)
        val scale = gainForRms(rms)
        var clipped = 0
        var softLimited = 0
        var outPeak = 0.0

        for (index in samples.indices) {
            val scaled = samples[index] * scale
            val absVal = abs(scaled)
            val shaped = if (absVal > SOFT_KNEE_THRESHOLD) {
                softLimited++
                val sign = if (scaled >= 0f) 1f else -1f
                val excess = (absVal - SOFT_KNEE_THRESHOLD) / (1f - SOFT_KNEE_THRESHOLD)
                (sign * (SOFT_KNEE_THRESHOLD + (1f - SOFT_KNEE_THRESHOLD) * tanh(excess.toDouble()).toFloat()))
                    .coerceIn(-1f, 1f)
            } else {
                scaled
            }
            if (abs(shaped) >= CLIP_THRESHOLD) {
                clipped++
            }
            if (abs(shaped.toDouble()) > outPeak) {
                outPeak = abs(shaped.toDouble())
            }
            samples[index] = shaped
        }

        val snrDb = if (rms <= 1e-6 || noiseFloorRms <= 1e-6) {
            0f
        } else {
            (20.0 * log10(rms / noiseFloorRms)).toFloat()
        }
        return AudioFrameMetrics(
            rmsDbfs = dbfs(rms),
            peakDbfs = dbfs(outPeak),
            noiseFloorDbfs = dbfs(noiseFloorRms),
            snrDb = snrDb,
            appliedGain = scale,
            clippedSamples = clipped,
            softLimitedSamples = softLimited
        )
    }

    fun applyPcm16(pcm: ShortArray, count: Int = pcm.size, outBytes: ByteArray): AudioFrameMetrics {
        if (count <= 0) {
            return AudioFrameMetrics(-90f, -90f, dbfs(noiseFloorRms), 0f, gain, 0, 0)
        }
        val n = count.coerceAtMost(pcm.size)
        var sumSq = 0.0
        for (i in 0 until n) {
            val norm = pcm[i] / 32768.0
            sumSq += norm * norm
        }
        val rms = sqrt(sumSq / n)
        val scale = gainForRms(rms)
        var clipped = 0
        var softLimited = 0
        var outPeak = 0.0

        for (i in 0 until n) {
            val normScaled = (pcm[i] / 32768f) * scale
            val absVal = abs(normScaled)
            val shaped = if (absVal > SOFT_KNEE_THRESHOLD) {
                softLimited++
                val sign = if (normScaled >= 0f) 1f else -1f
                val excess = (absVal - SOFT_KNEE_THRESHOLD) / (1f - SOFT_KNEE_THRESHOLD)
                (sign * (SOFT_KNEE_THRESHOLD + (1f - SOFT_KNEE_THRESHOLD) * tanh(excess.toDouble()).toFloat()))
                    .coerceIn(-1f, 1f)
            } else {
                normScaled
            }
            if (abs(shaped) >= CLIP_THRESHOLD) {
                clipped++
            }
            if (abs(shaped.toDouble()) > outPeak) {
                outPeak = abs(shaped.toDouble())
            }
            val pcmOut = (shaped * 32767f).toInt().coerceIn(-32768, 32767)
            outBytes[i * 2] = pcmOut.toByte()
            outBytes[i * 2 + 1] = (pcmOut shr 8).toByte()
        }

        val snrDb = if (rms <= 1e-6 || noiseFloorRms <= 1e-6) {
            0f
        } else {
            (20.0 * log10(rms / noiseFloorRms)).toFloat()
        }
        return AudioFrameMetrics(
            rmsDbfs = dbfs(rms),
            peakDbfs = dbfs(outPeak),
            noiseFloorDbfs = dbfs(noiseFloorRms),
            snrDb = snrDb,
            appliedGain = scale,
            clippedSamples = clipped,
            softLimitedSamples = softLimited
        )
    }

    private fun updateNoiseFloor(rms: Double) {
        framesSeen++
        val floorCandidate = rms.coerceAtLeast(1e-6)
        if (framesSeen == 1L) {
            noiseFloorRms = floorCandidate.coerceIn(route.noiseGateFloorRms, 0.03)
            return
        }
        val alpha = if (floorCandidate < noiseFloorRms) 0.15 else 0.012
        noiseFloorRms = (noiseFloorRms + (floorCandidate - noiseFloorRms) * alpha)
            .coerceIn(route.noiseGateFloorRms, 0.05)
    }

    private fun dbfs(value: Double): Float =
        if (value <= 1e-6) -90f else (20.0 * log10(value)).toFloat().coerceIn(-90f, 0f)

    companion object {
        private const val SOFT_KNEE_THRESHOLD = 0.85f
        private const val CLIP_THRESHOLD = 0.99f
        private const val MIN_SPEECH_SNR_DB = 4.0
        private const val ADAPTIVE_WARMUP_FRAMES = 15L
    }
}
