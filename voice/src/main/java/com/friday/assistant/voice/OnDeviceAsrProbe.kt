package com.friday.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.wake.PcmAudioMath
import com.friday.assistant.wake.WakeWordEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

enum class OnDeviceLocaleSupportStatus {
    INSTALLED,
    SUPPORTED_DOWNLOADABLE,
    PENDING_DOWNLOAD,
    UNSUPPORTED,
    CHECK_ERROR
}

data class OnDeviceLocaleReport(
    val locale: String,
    val status: OnDeviceLocaleSupportStatus,
    val detail: String
)

data class MicHandoverResult(
    val iterations: Int,
    val successes: Int,
    val failures: Int,
    val p50Ms: Long,
    val p95Ms: Long,
    val samplesMs: List<Long>,
    val lastError: String?
)

@Singleton
class OnDeviceAsrProbe @Inject constructor(
    @ApplicationContext private val context: Context,
    private val wakeWordEngine: WakeWordEngine
) {
    fun isOnDeviceAvailable(): Boolean = SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    suspend fun checkLocales(
        locales: List<String> = listOf("en-IN", "hi-IN", "gu-IN", "en-US")
    ): List<OnDeviceLocaleReport> {
        if (!isOnDeviceAvailable()) {
            return locales.map {
                OnDeviceLocaleReport(
                    locale = it,
                    status = OnDeviceLocaleSupportStatus.UNSUPPORTED,
                    detail = "On-device SpeechRecognizer unavailable on this device"
                )
            }
        }
        return withContext(Dispatchers.Main) {
            val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            try {
                locales.map { locale ->
                    checkSingleLocale(recognizer, locale)
                }
            } finally {
                recognizer.destroy()
            }
        }
    }

    private suspend fun checkSingleLocale(
        recognizer: SpeechRecognizer,
        locale: String
    ): OnDeviceLocaleReport {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
        }
        val result = withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine { cont ->
                val direct = Executor { it.run() }
                recognizer.checkRecognitionSupport(
                    intent,
                    direct,
                    object : RecognitionSupportCallback {
                        override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                            val installed = recognitionSupport.installedOnDeviceLanguages
                            val pending = recognitionSupport.pendingOnDeviceLanguages
                            val supported = recognitionSupport.supportedOnDeviceLanguages
                            val status = when {
                                installed.any { it.equals(locale, ignoreCase = true) } ->
                                    OnDeviceLocaleSupportStatus.INSTALLED
                                pending.any { it.equals(locale, ignoreCase = true) } ->
                                    OnDeviceLocaleSupportStatus.PENDING_DOWNLOAD
                                supported.any { it.equals(locale, ignoreCase = true) } ->
                                    OnDeviceLocaleSupportStatus.SUPPORTED_DOWNLOADABLE
                                else -> OnDeviceLocaleSupportStatus.UNSUPPORTED
                            }
                            val detail = "installed=$installed, supported=$supported, pending=$pending"
                            if (cont.isActive) {
                                cont.resume(OnDeviceLocaleReport(locale, status, detail))
                            }
                        }

                        override fun onError(error: Int) {
                            if (cont.isActive) {
                                cont.resume(
                                    OnDeviceLocaleReport(
                                        locale = locale,
                                        status = OnDeviceLocaleSupportStatus.CHECK_ERROR,
                                        detail = "checkRecognitionSupport error=$error"
                                    )
                                )
                            }
                        }
                    }
                )
            }
        }
        return result ?: OnDeviceLocaleReport(
            locale = locale,
            status = OnDeviceLocaleSupportStatus.CHECK_ERROR,
            detail = "checkRecognitionSupport timed out"
        )
    }

    suspend fun benchmarkMicHandover(
        locale: String = "en-IN",
        iterations: Int = 5
    ): MicHandoverResult {
        val latencies = mutableListOf<Long>()
        var failures = 0
        var lastError: String? = null

        repeat(iterations) { idx ->
            // 1. Run wake engine briefly so AudioRecord actively holds the mic
            wakeWordEngine.start(keyword = "Hey Friday", sensitivity = 0.5f)
            kotlinx.coroutines.delay(250L)

            // 2. Measure stop -> onReadyForSpeech
            val handoverStartMs = SystemClock.elapsedRealtime()
            wakeWordEngine.stop()

            val stepResult = withContext(Dispatchers.Main) {
                awaitSpeechReady(locale = locale, startElapsedMs = handoverStartMs)
            }
            if (stepResult.latencyMs != null) {
                latencies += stepResult.latencyMs
                SafeLog.i(TAG, "Handover #$idx ($locale): ${stepResult.latencyMs} ms")
            } else {
                failures++
                lastError = stepResult.error
                SafeLog.w(TAG, "Handover #$idx ($locale) failed: ${stepResult.error}")
            }
        }

        return MicHandoverResult(
            iterations = iterations,
            successes = latencies.size,
            failures = failures,
            p50Ms = PcmAudioMath.percentile(latencies, 0.50),
            p95Ms = PcmAudioMath.percentile(latencies, 0.95),
            samplesMs = latencies,
            lastError = lastError
        )
    }

    private data class StepHandover(val latencyMs: Long?, val error: String?)

    private suspend fun awaitSpeechReady(
        locale: String,
        startElapsedMs: Long
    ): StepHandover {
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        try {
            val res = withTimeoutOrNull(5_000L) {
                suspendCancellableCoroutine { cont ->
                    recognizer.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            val elapsed = SystemClock.elapsedRealtime() - startElapsedMs
                            if (cont.isActive) cont.resume(StepHandover(elapsed, null))
                        }

                        override fun onError(error: Int) {
                            if (cont.isActive) {
                                cont.resume(StepHandover(null, "SpeechRecognizer error=$error"))
                            }
                        }

                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}
                        override fun onPartialResults(partialResults: Bundle?) {}
                        override fun onResults(results: Bundle?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                        )
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    }
                    recognizer.startListening(intent)
                }
            }
            return res ?: StepHandover(null, "onReadyForSpeech timed out (5000ms)")
        } finally {
            runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
        }
    }

    companion object {
        private const val TAG = "AsrProbe"
    }
}
