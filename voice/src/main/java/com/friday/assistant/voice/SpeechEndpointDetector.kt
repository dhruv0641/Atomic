package com.friday.assistant.voice

/**
 * Pure-Kotlin speech endpoint detector combining Silero VAD probabilities, SNR, and adaptive hangover.
 * Designed for 16 kHz / 32 ms frames (512 samples/frame) with zero allocations per frame.
 */
class SpeechEndpointDetector(
    private val frameDurationMs: Long = 32L,
    private val speechStartProbability: Float = 0.55f,
    private val speechContinueProbability: Float = 0.42f,
    private val minSpeechSnrDb: Float = 5.0f,
    private val minSpeechFrames: Int = 3,
    private val baseTrailingSilenceMs: Long = 640L,
    private val longUtteranceTrailingSilenceMs: Long = 860L,
    private val wakeGraceWindowMs: Long = 1_200L
) {
    enum class Signal {
        WAITING_FOR_SPEECH,
        SPEECH_STARTED,
        SPEECH_CONTINUING,
        ENDPOINT_REACHED
    }

    private var elapsedMs: Long = 0L
    private var consecutiveSpeechFrames: Int = 0
    private var totalSpeechFrames: Int = 0
    private var trailingSilenceMs: Long = 0L
    private var speechStarted: Boolean = false
    private var endpointEmitted: Boolean = false

    fun reset() {
        elapsedMs = 0L
        consecutiveSpeechFrames = 0
        totalSpeechFrames = 0
        trailingSilenceMs = 0L
        speechStarted = false
        endpointEmitted = false
    }

    fun hasSpeechStarted(): Boolean = speechStarted

    fun processFrame(
        vadProbability: Float,
        snrDb: Float,
        fromWakeHandover: Boolean = false
    ): Signal {
        if (endpointEmitted) return Signal.ENDPOINT_REACHED
        elapsedMs += frameDurationMs

        val threshold = if (speechStarted) speechContinueProbability else speechStartProbability
        val isSpeech = vadProbability >= threshold && snrDb >= minSpeechSnrDb

        if (isSpeech) {
            consecutiveSpeechFrames++
            totalSpeechFrames++
            trailingSilenceMs = 0L
            if (!speechStarted && consecutiveSpeechFrames >= minSpeechFrames) {
                speechStarted = true
                return Signal.SPEECH_STARTED
            }
            return if (speechStarted) Signal.SPEECH_CONTINUING else Signal.WAITING_FOR_SPEECH
        }

        consecutiveSpeechFrames = 0
        if (!speechStarted) {
            return Signal.WAITING_FOR_SPEECH
        }

        trailingSilenceMs += frameDurationMs
        val requiredHangover = when {
            fromWakeHandover && elapsedMs < wakeGraceWindowMs -> longUtteranceTrailingSilenceMs
            totalSpeechFrames >= 35 -> longUtteranceTrailingSilenceMs
            else -> baseTrailingSilenceMs
        }

        return if (trailingSilenceMs >= requiredHangover) {
            endpointEmitted = true
            Signal.ENDPOINT_REACHED
        } else {
            Signal.SPEECH_CONTINUING
        }
    }
}
