package com.friday.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.friday.assistant.core.logging.SafeLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class AsrRecognitionOutcome(
    val text: String?,
    val usedOnDevice: Boolean,
    val errorMessage: String? = null
)

@Singleton
class LiveAsrSession @Inject constructor(
    @ApplicationContext private val context: Context,
    private val asrProbe: OnDeviceAsrProbe
) {
    private var activeRecognizer: SpeechRecognizer? = null
    private var activeDeferred: CompletableDeferred<AsrRecognitionOutcome>? = null
    private var usingOnDevice = false
    private val cachedOnDeviceLocales = ConcurrentHashMap<String, Boolean>()

    suspend fun prewarmLocale(localeBcp47: String) {
        if (cachedOnDeviceLocales.containsKey(localeBcp47)) return
        val reports = runCatching { asrProbe.checkLocales(listOf(localeBcp47)) }.getOrNull()
        val status = reports?.firstOrNull()?.status
        if (status != null) {
            cachedOnDeviceLocales[localeBcp47] = (status == OnDeviceLocaleSupportStatus.INSTALLED)
        }
    }

    suspend fun recognizeSingleTurn(
        localeBcp47: String,
        onPartialResult: (String) -> Unit,
        onRmsChangedDb: (Float) -> Unit,
        onReadyForSpeech: () -> Unit = {}
    ): AsrRecognitionOutcome {
        val preferOnDevice = cachedOnDeviceLocales[localeBcp47] ?: run {
            val reports = runCatching { asrProbe.checkLocales(listOf(localeBcp47)) }.getOrNull()
            val status = reports?.firstOrNull()?.status
            val installed = status == OnDeviceLocaleSupportStatus.INSTALLED
            if (status != null) {
                cachedOnDeviceLocales[localeBcp47] = installed
            }
            installed
        }

        val deferred = CompletableDeferred<AsrRecognitionOutcome>()
        activeDeferred = deferred
        usingOnDevice = preferOnDevice

        withContext(Dispatchers.Main) {
            runCatching { activeRecognizer?.destroy() }
            val recognizer = if (preferOnDevice && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                usingOnDevice = false
                SpeechRecognizer.createSpeechRecognizer(context)
            }
            activeRecognizer = recognizer

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    SafeLog.d(TAG, "ASR ready (onDevice=$usingOnDevice, locale=$localeBcp47)")
                    onReadyForSpeech()
                }

                override fun onBeginningOfSpeech() {}

                override fun onRmsChanged(rmsdB: Float) {
                    onRmsChangedDb(rmsdB)
                }

                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                    if (text.isNotBlank()) onPartialResult(text)
                }

                override fun onResults(results: Bundle?) {
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                    if (!deferred.isCompleted) {
                        deferred.complete(
                            AsrRecognitionOutcome(
                                text = text,
                                usedOnDevice = usingOnDevice
                            )
                        )
                    }
                }

                override fun onError(error: Int) {
                    val message = mapSpeechError(error)
                    if (!deferred.isCompleted) {
                        deferred.complete(
                            AsrRecognitionOutcome(
                                text = null,
                                usedOnDevice = usingOnDevice,
                                errorMessage = message
                            )
                        )
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeBcp47)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                if (usingOnDevice) {
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                }
            }
            recognizer.startListening(intent)
        }

        return try {
            withTimeoutOrNull(30_000L) { deferred.await() }
                ?: AsrRecognitionOutcome(
                    text = null,
                    usedOnDevice = usingOnDevice,
                    errorMessage = "Speech recognition timed out."
                )
        } finally {
            withContext(Dispatchers.Main) {
                runCatching { activeRecognizer?.destroy() }
                activeRecognizer = null
                activeDeferred = null
            }
        }
    }

    suspend fun finishListening() {
        withContext(Dispatchers.Main) {
            runCatching { activeRecognizer?.stopListening() }
        }
    }

    suspend fun cancel() {
        activeDeferred?.let { def ->
            if (!def.isCompleted) {
                def.complete(AsrRecognitionOutcome(text = null, usedOnDevice = usingOnDevice, errorMessage = null))
            }
        }
        withContext(Dispatchers.Main) {
            runCatching { activeRecognizer?.cancel() }
            runCatching { activeRecognizer?.destroy() }
            activeRecognizer = null
        }
    }

    private fun mapSpeechError(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
        SpeechRecognizer.ERROR_CLIENT -> "Speech client error"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required"
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network error during speech recognition"
        SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch any speech"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer busy"
        SpeechRecognizer.ERROR_SERVER -> "Speech server error"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Selected language unavailable for speech recognition"
        else -> "Speech recognizer error ($code)"
    }

    companion object {
        private const val TAG = "LiveAsrSession"
    }
}
