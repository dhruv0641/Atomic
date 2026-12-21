package com.friday.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.friday.assistant.core.logging.SafeLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import com.friday.assistant.settings.SettingsRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

object PronunciationNormalizer {
    fun apply(text: String, overrides: Map<String, String>): String {
        if (overrides.isEmpty() || text.isBlank()) return text
        var result = text
        overrides.forEach { (term, spokenForm) ->
            if (term.isNotBlank() && spokenForm.isNotBlank()) {
                result = result.replace(
                    Regex("\\b${Regex.escape(term.trim())}\\b", RegexOption.IGNORE_CASE),
                    spokenForm.trim()
                )
            }
        }
        return result
    }
}

@Singleton
class TtsSpeechEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository? = null
) {
    private val initMutex = Mutex()
    private var tts: TextToSpeech? = null
    private var initializedOk = false

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _playbackStartedElapsedMs = MutableStateFlow(0L)
    val playbackStartedElapsedMs: StateFlow<Long> = _playbackStartedElapsedMs.asStateFlow()

    private val pendingUtterances = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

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
                if (_playbackStartedElapsedMs.value == 0L) {
                    _playbackStartedElapsedMs.value = SystemClock.elapsedRealtime()
                }
            }

            override fun onDone(utteranceId: String?) {
                completeUtterance(utteranceId, success = true)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                completeUtterance(utteranceId, success = false)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                completeUtterance(utteranceId, success = false)
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                completeUtterance(utteranceId, success = false)
            }
        })
        tts = engine
        initializedOk = true
        engine
    }

    private fun completeUtterance(utteranceId: String?, success: Boolean) {
        val deferred = if (utteranceId != null) {
            pendingUtterances.remove(utteranceId)
        } else {
            null
        }
        if (pendingUtterances.isEmpty()) {
            _isSpeaking.value = false
            _playbackStartedElapsedMs.value = 0L
        }
        deferred?.complete(success)
    }

    suspend fun prewarm() {
        ensureInitialized()
    }

    suspend fun availableVoices(localeBcp47: String = "en-IN"): List<String> {
        val engine = ensureInitialized() ?: return emptyList()
        val lang = Locale.forLanguageTag(localeBcp47).language
        return runCatching {
            engine.voices
                ?.filter { it.locale?.language.equals(lang, ignoreCase = true) }
                ?.map { it.name }
                ?.sorted()
                ?: emptyList()
        }.getOrDefault(emptyList())
    }

    suspend fun speak(
        text: String,
        localeBcp47: String = "en-IN",
        speechRate: Float = 1.0f,
        pitch: Float = 1.0f,
        voiceName: String? = null,
        pauseAfterMs: Long = 0L,
        pronunciationOverrides: Map<String, String> = emptyMap(),
        flushQueue: Boolean = false
    ): Boolean {
        return enqueueSpeak(
            text = text,
            localeBcp47 = localeBcp47,
            speechRate = speechRate,
            pitch = pitch,
            voiceName = voiceName,
            pauseAfterMs = pauseAfterMs,
            pronunciationOverrides = pronunciationOverrides,
            flushQueue = flushQueue
        ) != null
    }

    suspend fun speakAndAwait(
        text: String,
        localeBcp47: String = "en-IN",
        speechRate: Float = 1.0f,
        pitch: Float = 1.0f,
        voiceName: String? = null,
        pauseAfterMs: Long = 0L,
        pronunciationOverrides: Map<String, String> = emptyMap(),
        flushQueue: Boolean = true,
        timeoutMs: Long = 12_000L
    ): Boolean {
        val deferred = enqueueSpeak(
            text = text,
            localeBcp47 = localeBcp47,
            speechRate = speechRate,
            pitch = pitch,
            voiceName = voiceName,
            pauseAfterMs = pauseAfterMs,
            pronunciationOverrides = pronunciationOverrides,
            flushQueue = flushQueue
        ) ?: return false
        val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (result == null) stop()
        return result ?: false
    }

    private suspend fun enqueueSpeak(
        text: String,
        localeBcp47: String,
        speechRate: Float,
        pitch: Float,
        voiceName: String?,
        pauseAfterMs: Long,
        pronunciationOverrides: Map<String, String>,
        flushQueue: Boolean
    ): CompletableDeferred<Boolean>? {
        val normalized = PronunciationNormalizer.apply(text.trim(), pronunciationOverrides)
        if (normalized.isEmpty()) return null
        val engine = ensureInitialized() ?: return null

        val utteranceId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Boolean>()
        pendingUtterances[utteranceId] = deferred
        _isSpeaking.value = true
        if (_playbackStartedElapsedMs.value == 0L) {
            _playbackStartedElapsedMs.value = SystemClock.elapsedRealtime()
        }

        val queued = withContext(Dispatchers.Main) {
            val targetLocale = Locale.forLanguageTag(localeBcp47)
            val langResult = engine.setLanguage(targetLocale)
            if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                langResult == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                engine.setLanguage(Locale.forLanguageTag("en-IN"))
            }
            if (!voiceName.isNullOrBlank() && !voiceName.equals("Default", ignoreCase = true)) {
                engine.voices?.firstOrNull { it.name.equals(voiceName, ignoreCase = true) }?.let {
                    runCatching { engine.voice = it }
                }
            }
            if (settingsRepository?.settings?.first()?.privateMode == true) {
                val offlineVoice = engine.voices?.filter { !it.isNetworkConnectionRequired }
                    ?.firstOrNull { it.locale.language == targetLocale.language }
                    ?: return@withContext false
                if (engine.setVoice(offlineVoice) != TextToSpeech.SUCCESS) return@withContext false
            }
            engine.setSpeechRate(speechRate.coerceIn(0.6f, 1.8f))
            engine.setPitch(pitch.coerceIn(0.65f, 1.5f))
            val queueMode = if (flushQueue) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            if (flushQueue) {
                pendingUtterances.keys.filter { it != utteranceId }.forEach { oldId ->
                    pendingUtterances.remove(oldId)?.complete(false)
                }
            }
            val params = Bundle()
            val ok = engine.speak(normalized, queueMode, params, utteranceId) == TextToSpeech.SUCCESS
            if (ok && pauseAfterMs > 0L) {
                engine.playSilentUtterance(
                    pauseAfterMs.coerceIn(0L, 600L),
                    TextToSpeech.QUEUE_ADD,
                    "pause-$utteranceId"
                )
            }
            ok
        }
        if (!queued) {
            pendingUtterances.remove(utteranceId)
            if (pendingUtterances.isEmpty()) {
                _isSpeaking.value = false
                _playbackStartedElapsedMs.value = 0L
            }
            return null
        }
        return deferred
    }

    fun stop() {
        _isSpeaking.value = false
        _playbackStartedElapsedMs.value = 0L
        pendingUtterances.values.forEach { it.complete(false) }
        pendingUtterances.clear()
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        initializedOk = false
    }

    companion object {
        private const val TAG = "TtsSpeechEngine"
    }
}
