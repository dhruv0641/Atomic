package com.friday.assistant.system

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.SpeechRecognizer
import com.friday.assistant.core.logging.SafeLog
import java.util.concurrent.ConcurrentHashMap

/**
 * Working RecognitionService backing Friday's VoiceInteractionService declaration.
 * Delegates to the device's on-device/system RecognitionService (excluding Friday itself
 * to prevent recursion) and forwards full RecognitionListener + RecognitionSupport callbacks.
 */
class FridayRecognitionService : RecognitionService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val recognizers = ConcurrentHashMap<Callback, SpeechRecognizer>()

    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        mainHandler.post {
            val recognizer = try {
                createDelegateRecognizer()
            } catch (se: SecurityException) {
                SafeLog.w(TAG, "Permission missing for delegate RecognitionService: ${se.message}")
                runCatching { listener.error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) }
                return@post
            } catch (t: Throwable) {
                SafeLog.w(TAG, "Delegate RecognitionService init failed: ${t.message}")
                runCatching { listener.error(SpeechRecognizer.ERROR_CLIENT) }
                return@post
            }
            if (recognizer == null) {
                SafeLog.w(TAG, "No external RecognitionService found on device")
                runCatching { listener.error(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) }
                return@post
            }

            recognizers[listener]?.let { existing ->
                runCatching { existing.destroy() }
            }
            recognizers[listener] = recognizer

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    runCatching { listener.readyForSpeech(params ?: Bundle()) }
                }

                override fun onBeginningOfSpeech() {
                    runCatching { listener.beginningOfSpeech() }
                }

                override fun onRmsChanged(rmsdB: Float) {
                    runCatching { listener.rmsChanged(rmsdB) }
                }

                override fun onBufferReceived(buffer: ByteArray?) {
                    if (buffer != null) {
                        runCatching { listener.bufferReceived(buffer) }
                    }
                }

                override fun onEndOfSpeech() {
                    runCatching { listener.endOfSpeech() }
                }

                override fun onError(error: Int) {
                    recognizers.remove(listener)
                    runCatching { listener.error(error) }
                    runCatching { recognizer.destroy() }
                }

                override fun onResults(results: Bundle?) {
                    recognizers.remove(listener)
                    runCatching { listener.results(results ?: Bundle()) }
                    runCatching { recognizer.destroy() }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    runCatching { listener.partialResults(partialResults ?: Bundle()) }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {
                    // No direct RecognitionService.Callback equivalent
                }
            })

            try {
                recognizer.startListening(recognizerIntent)
            } catch (se: SecurityException) {
                SafeLog.w(TAG, "Start listening denied: ${se.message}")
                recognizers.remove(listener)
                runCatching { listener.error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) }
                runCatching { recognizer.destroy() }
            }
        }
    }

    override fun onStopListening(listener: Callback) {
        mainHandler.post {
            runCatching { recognizers[listener]?.stopListening() }
        }
    }

    override fun onCancel(listener: Callback) {
        mainHandler.post {
            val recognizer = recognizers.remove(listener) ?: return@post
            runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
        }
    }

    override fun onCheckRecognitionSupport(
        recognizerIntent: Intent,
        supportCallback: SupportCallback
    ) {
        mainHandler.post {
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
                supportCallback.onError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
                return@post
            }
            val recognizer = try {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            } catch (t: Throwable) {
                SafeLog.w(TAG, "On-device support check failed: ${t.message}")
                runCatching { supportCallback.onError(SpeechRecognizer.ERROR_CLIENT) }
                return@post
            }
            recognizer.checkRecognitionSupport(
                recognizerIntent,
                mainExecutor,
                object : RecognitionSupportCallback {
                    override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                        runCatching { supportCallback.onSupportResult(recognitionSupport) }
                        runCatching { recognizer.destroy() }
                    }

                    override fun onError(error: Int) {
                        runCatching { supportCallback.onError(error) }
                        runCatching { recognizer.destroy() }
                    }
                }
            )
        }
    }

    override fun onDestroy() {
        mainHandler.post {
            recognizers.values.forEach { recognizer ->
                runCatching { recognizer.destroy() }
            }
            recognizers.clear()
        }
        super.onDestroy()
    }

    private fun createDelegateRecognizer(): SpeechRecognizer? {
        if (SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            return SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
        }
        val candidates = packageManager.queryIntentServices(
            Intent(SERVICE_INTERFACE),
            0
        )
        val external = candidates.firstOrNull { info ->
            info.serviceInfo != null && info.serviceInfo.packageName != packageName
        } ?: return null

        val component = ComponentName(
            external.serviceInfo.packageName,
            external.serviceInfo.name
        )
        return SpeechRecognizer.createSpeechRecognizer(this, component)
    }

    companion object {
        private const val TAG = "FridayRecogSvc"
    }
}
