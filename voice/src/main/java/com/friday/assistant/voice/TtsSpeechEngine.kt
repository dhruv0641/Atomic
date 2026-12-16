package com.friday.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.friday.assistant.core.logging.SafeLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TtsSpeechEngine @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val initMutex = Mutex()
    private var tts: TextToSpeech? = null
    private var initializedOk = false

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private suspend fun ensureInitialized(): TextToSpeech? = initMutex.withLock {
        if (tts != null && initializedOk) return tts
        val ready = CompletableDeferred<Boolean>()
        val engine = withContext(Dispatchers.Main) {
            TextToSpeech(context) { status ->
                if (!ready.isCompleted) {
                    ready.complete(status == TextToSpeech.SUCCESS)
                }
            }
        }
        val ok = withTimeoutOrNull(6_000L) { ready.await() } ?: false
        if (!ok) {
            SafeLog.w(TAG, "TextToSpeech failed to initialize")
            runCatching { engine.shutdown() }
            return null
        }

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        engine.setAudioAttributes(attrs)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                _isSpeaking.value = true
            }

            override fun onDone(utteranceId: String?) {
                _isSpeaking.value = false
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                _isSpeaking.value = false
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                _isSpeaking.value = false
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                _isSpeaking.value = false
            }
        })
        tts = engine
        initializedOk = true
        engine
    }

    suspend fun speak(
        text: String,
        localeBcp47: String = "en-IN",
        speechRate: Float = 1.0f,
        flushQueue: Boolean = false
    ): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val engine = ensureInitialized() ?: return false

        return withContext(Dispatchers.Main) {
            val targetLocale = Locale.forLanguageTag(localeBcp47)
            val langResult = engine.setLanguage(targetLocale)
            if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                langResult == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                engine.setLanguage(Locale.forLanguageTag("en-IN"))
            }
            engine.setSpeechRate(speechRate.coerceIn(0.6f, 1.8f))
            val queueMode = if (flushQueue) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val params = Bundle()
            val utteranceId = UUID.randomUUID().toString()
            engine.speak(clean, queueMode, params, utteranceId) == TextToSpeech.SUCCESS
        }
    }

    fun stop() {
        _isSpeaking.value = false
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        _isSpeaking.value = false
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        initializedOk = false
    }

    companion object {
        private const val TAG = "TtsSpeechEngine"
    }
}
