package com.friday.assistant.wake

import android.content.Context
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.Closeable
import javax.inject.Inject

class SherpaSileroVad @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun createSession(
        threshold: Float = 0.5f,
        minSilenceDurationSec: Float = 0.25f,
        minSpeechDurationSec: Float = 0.20f,
        maxSpeechDurationSec: Float = 15.0f
    ): Session {
        val config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = MODEL_ASSET,
                threshold = threshold,
                minSilenceDuration = minSilenceDurationSec,
                minSpeechDuration = minSpeechDurationSec,
                windowSize = WINDOW_SIZE,
                maxSpeechDuration = maxSpeechDurationSec
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
            provider = "cpu",
            debug = false
        )
        return Session(Vad(assetManager = context.assets, config = config))
    }

    class Session internal constructor(private val vad: Vad) : Closeable {
        private val lock = Any()
        private var released = false

        fun computeProbability(window512: FloatArray): Float {
            require(window512.size == WINDOW_SIZE) {
                "Silero VAD expects $WINDOW_SIZE samples, got ${window512.size}"
            }
            synchronized(lock) {
                if (released) return 0f
                return vad.compute(window512)
            }
        }

        fun acceptWaveform(samples: FloatArray) {
            synchronized(lock) {
                if (!released) vad.acceptWaveform(samples)
            }
        }

        fun isSpeechDetected(): Boolean = synchronized(lock) {
            !released && vad.isSpeechDetected()
        }

        fun reset() {
            synchronized(lock) {
                if (!released) vad.reset()
            }
        }

        override fun close() {
            synchronized(lock) {
                if (!released) {
                    released = true
                    vad.release()
                }
            }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val WINDOW_SIZE = 512
        private const val MODEL_ASSET = "sherpa/silero_vad.onnx"
    }
}
