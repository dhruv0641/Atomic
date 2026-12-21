package com.friday.assistant.voice

/**
 * Playback-aware full-duplex barge-in detector (§8.6 / P2-5).
 *
 * Uses AEC convergence window, TTS/playback reference suppression (raising energy/VAD bar slightly
 * if hardware AEC is absent or TTS started very recently), and consecutive speech frame counting
 * so near-end user speech interrupts Friday cleanly without self-triggering.
 */
class BargeInDetector(
    private val baseVadThreshold: Float = 0.70f,
    private val baseMinRmsDbfs: Float = -38.0f,
    private val baseMinSnrDb: Float = 6.0f,
    private val requiredConsecutiveFrames: Int = 3,
    private val aecConvergenceMs: Long = 400L
) {
    private var consecutiveSpeechFrames: Int = 0

    fun reset() {
        consecutiveSpeechFrames = 0
    }

    fun evaluateFrame(
        isPlaybackActive: Boolean,
        elapsedSincePlaybackStartMs: Long,
        vadProbability: Float,
        rmsDbfs: Float,
        snrDb: Float,
        aecEnabled: Boolean,
        isTtsPlayback: Boolean
    ): Boolean {
        if (!isPlaybackActive || elapsedSincePlaybackStartMs < aecConvergenceMs) {
            consecutiveSpeechFrames = 0
            return false
        }

        // Reference suppression: Android TTS playback on speaker without hardware AEC needs a stricter
        // near-end margin so Friday never triggers barge-in on her own voice.
        val vadThreshold = when {
            !aecEnabled -> (baseVadThreshold + 0.14f).coerceAtMost(0.92f)
            isTtsPlayback -> (baseVadThreshold + 0.06f).coerceAtMost(0.88f)
            else -> baseVadThreshold
        }
        val minRms = when {
            !aecEnabled -> baseMinRmsDbfs + 8.0f
            isTtsPlayback -> baseMinRmsDbfs + 4.0f
            else -> baseMinRmsDbfs
        }

        return if (vadProbability >= vadThreshold && rmsDbfs >= minRms && snrDb >= baseMinSnrDb) {
            consecutiveSpeechFrames++
            if (consecutiveSpeechFrames >= requiredConsecutiveFrames) {
                consecutiveSpeechFrames = 0
                true
            } else {
                false
            }
        } else {
            consecutiveSpeechFrames = 0
            false
        }
    }
}
