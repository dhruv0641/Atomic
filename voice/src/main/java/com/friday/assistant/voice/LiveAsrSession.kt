package com.friday.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.VisibleForTesting
import com.friday.assistant.core.audio.AudioClientRole
import com.friday.assistant.core.audio.AudioSessionLease
import com.friday.assistant.core.audio.AudioSessionManager
import com.friday.assistant.core.logging.SafeLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

data class AsrRecognitionOutcome(
    val text: String?,
    val usedOnDevice: Boolean,
    val errorMessage: String? = null,
    val errorCode: Int? = null,
    val preRollDroppedOnFallback: Boolean = false
)

internal data class AsrAttemptResult(
    val outcome: AsrRecognitionOutcome,
    val errorCode: Int? = null,
    val readyReached: Boolean = false,
    val sawSpeechStart: Boolean = false,
    val elapsedSinceStartMs: Long = 0L,
    val elapsedSinceReadyMs: Long = 0L
)

internal object AsrAttemptPolicy {
    fun resolveResultsText(
        bundleTexts: List<String>?,
        lastSegmentText: String,
        lastPartialText: String
    ): String? {
        val primary = bundleTexts?.firstOrNull { it.isNotBlank() }?.trim()
        if (!primary.isNullOrBlank()) return primary
        val seg = lastSegmentText.trim()
        if (seg.isNotBlank()) return seg
        val partial = lastPartialText.trim()
        return partial.ifBlank { null }
    }

    fun resolveErrorFallback(
        errorCode: Int,
        lastSegmentText: String,
        lastPartialText: String
    ): String? {
        val recoverable = errorCode == SpeechRecognizer.ERROR_NO_MATCH ||
            errorCode == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
            errorCode == SpeechRecognizer.ERROR_AUDIO
        if (!recoverable) return null
        return resolveResultsText(null, lastSegmentText, lastPartialText)
    }

    fun mergeSegmentText(existing: String, segment: String): String {
        val clean = segment.trim()
        if (clean.isEmpty()) return existing
        if (existing.isBlank()) return clean
        if (clean.startsWith(existing, ignoreCase = true)) return clean
        if (existing.endsWith(clean, ignoreCase = true)) return existing
        return "$existing $clean"
    }

    fun shouldRetryWithSystemRecognizer(
        usedOnDevice: Boolean,
        cancelled: Boolean,
        finishRequested: Boolean,
        attempt: AsrAttemptResult
    ): Boolean {
        if (!usedOnDevice || cancelled) return false
        if (!attempt.outcome.text.isNullOrBlank()) return false
        val code = attempt.errorCode ?: return !attempt.readyReached
        if (code == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) return false
        if (finishRequested && (attempt.readyReached || !attempt.sawSpeechStart) &&
            (code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        ) return false
        return when (code) {
            SpeechRecognizer.ERROR_AUDIO,
            SpeechRecognizer.ERROR_CLIENT,
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
            SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> true
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                !attempt.readyReached ||
                    attempt.elapsedSinceStartMs < 1500L ||
                    (!attempt.sawSpeechStart && !finishRequested && attempt.elapsedSinceReadyMs < 2500L)
            }
            else -> false
        }
    }
}

@Singleton
class LiveAsrSession @Inject constructor(
    @ApplicationContext private val context: Context,
    private val asrProbe: OnDeviceAsrProbe,
    private val audioSessionManager: AudioSessionManager
) {
    constructor(
        context: Context,
        asrProbe: OnDeviceAsrProbe
    ) : this(context, asrProbe, AudioSessionManager())

    @Volatile
    private var activeRecognizer: SpeechRecognizer? = null
    @Volatile
    private var activeDeferred: CompletableDeferred<AsrAttemptResult>? = null
    @Volatile
    private var activeReadySignal: CompletableDeferred<Boolean>? = null
    @Volatile
    private var activeLastPartial: String = ""
    @Volatile
    private var activeMicSource: MicrophonePcmSource? = null

    private val recognitionMutex = Mutex()
    private val attemptSeq = AtomicLong(0L)
    private var usingOnDevice = false
    private val turnCancelled = AtomicBoolean(false)
    private val finishRequested = AtomicBoolean(false)
    private val sawSpeechStart = AtomicBoolean(false)
    private val readyAtElapsedMs = AtomicLong(0L)
    private val cachedOnDeviceLocales = ConcurrentHashMap<String, Boolean>()

    val isRecognizing: Boolean get() = activeDeferred?.isCompleted == false

    fun hasHeardSpeech(): Boolean = sawSpeechStart.get() || activeLastPartial.isNotBlank()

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
        offlineOnly: Boolean = false,
        onPartialResult: (String) -> Unit,
        onRmsChangedDb: (Float) -> Unit,
        onReadyForSpeech: () -> Unit = {},
        preRollPcm16: ShortArray = ShortArray(0),
        onCaptureTelemetry: (AudioCaptureTelemetry) -> Unit = {}
    ): AsrRecognitionOutcome = recognitionMutex.withLock {
        recognizeSingleTurnInternal(
            localeBcp47 = localeBcp47,
            onPartialResult = onPartialResult,
            onRmsChangedDb = onRmsChangedDb,
            onReadyForSpeech = onReadyForSpeech,
            audioSourcePipe = null,
            forceSystemRecognizer = false,
            allowSystemFallback = !offlineOnly,
            preRollPcm16 = preRollPcm16,
            onCaptureTelemetry = onCaptureTelemetry
        )
    }

    suspend fun recognizeWakeTurn(
        localeBcp47: String,
        onPartialResult: (String) -> Unit
    ): AsrRecognitionOutcome = recognitionMutex.withLock {
        recognizeSingleTurnInternal(
            localeBcp47 = localeBcp47,
            onPartialResult = onPartialResult,
            onRmsChangedDb = {},
            onReadyForSpeech = {},
            audioSourcePipe = null,
            forceSystemRecognizer = false,
            allowSystemFallback = false
        )
    }

    @VisibleForTesting
    suspend fun recognizeFromPcmPipeForTest(
        localeBcp47: String,
        audioSourcePipe: ParcelFileDescriptor,
        forceSystemRecognizer: Boolean = false,
        onPartialResult: (String) -> Unit = {},
        onReadyForSpeech: () -> Unit = {}
    ): AsrRecognitionOutcome = recognitionMutex.withLock {
        recognizeSingleTurnInternal(
            localeBcp47 = localeBcp47,
            onPartialResult = onPartialResult,
            onRmsChangedDb = {},
            onReadyForSpeech = onReadyForSpeech,
            audioSourcePipe = audioSourcePipe,
            forceSystemRecognizer = forceSystemRecognizer
        )
    }

    private suspend fun recognizeSingleTurnInternal(
        localeBcp47: String,
        onPartialResult: (String) -> Unit,
        onRmsChangedDb: (Float) -> Unit,
        onReadyForSpeech: () -> Unit,
        audioSourcePipe: ParcelFileDescriptor?,
        forceSystemRecognizer: Boolean,
        allowSystemFallback: Boolean = true,
        preRollPcm16: ShortArray = ShortArray(0),
        onCaptureTelemetry: (AudioCaptureTelemetry) -> Unit = {}
    ): AsrRecognitionOutcome {
        turnCancelled.set(false)
        finishRequested.set(false)

        val preferOnDevice = if (forceSystemRecognizer) {
            false
        } else {
            cachedOnDeviceLocales[localeBcp47] ?: run {
                val reports = runCatching { asrProbe.checkLocales(listOf(localeBcp47)) }.getOrNull()
                val status = reports?.firstOrNull()?.status
                val installed = status == OnDeviceLocaleSupportStatus.INSTALLED
                if (status != null) {
                    cachedOnDeviceLocales[localeBcp47] = installed
                }
                installed
            }
        }

        val tryOnDevice = preferOnDevice && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        if (!tryOnDevice && !allowSystemFallback) {
            return AsrRecognitionOutcome(null, true, "On-device speech model is not installed for $localeBcp47")
        }
        val firstAttempt = runSingleAttempt(
            useOnDevice = tryOnDevice,
            localeBcp47 = localeBcp47,
            onPartialResult = onPartialResult,
            onRmsChangedDb = onRmsChangedDb,
            onReadyForSpeech = onReadyForSpeech,
            audioSourcePipe = audioSourcePipe,
            preRollPcm16 = preRollPcm16,
            onCaptureTelemetry = onCaptureTelemetry
        )

        val shouldFallback = allowSystemFallback && audioSourcePipe == null && AsrAttemptPolicy.shouldRetryWithSystemRecognizer(
            usedOnDevice = tryOnDevice,
            cancelled = turnCancelled.get(),
            finishRequested = finishRequested.get(),
            attempt = firstAttempt
        )
        if (!shouldFallback) {
            return firstAttempt.outcome.copy(errorCode = firstAttempt.errorCode)
        }

        SafeLog.w(
            TAG,
            "On-device ASR failed cleanly (code=${firstAttempt.errorCode}, ready=${firstAttempt.readyReached}, " +
                "elapsed=${firstAttempt.elapsedSinceStartMs}ms); falling back to system SpeechRecognizer"
        )
        if (firstAttempt.errorCode == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
            firstAttempt.errorCode == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
        ) {
            cachedOnDeviceLocales[localeBcp47] = false
        }
        val droppedPreRoll = preRollPcm16.isNotEmpty()
        if (droppedPreRoll) {
            SafeLog.w(
                TAG,
                "System SpeechRecognizer fallback cannot consume ${preRollPcm16.size} pre-roll PCM samples directly; surfacing limitation"
            )
        }
        finishRequested.set(false)
        val fallbackAttempt = runSingleAttempt(
            useOnDevice = false,
            localeBcp47 = localeBcp47,
            onPartialResult = onPartialResult,
            onRmsChangedDb = onRmsChangedDb,
            onReadyForSpeech = onReadyForSpeech,
            audioSourcePipe = null,
            preRollPcm16 = ShortArray(0),
            onCaptureTelemetry = onCaptureTelemetry
        )
        return if (!fallbackAttempt.outcome.text.isNullOrBlank() || fallbackAttempt.outcome.errorMessage != null) {
            fallbackAttempt.outcome.copy(
                errorCode = fallbackAttempt.errorCode,
                preRollDroppedOnFallback = droppedPreRoll
            )
        } else {
            firstAttempt.outcome.copy(
                errorCode = firstAttempt.errorCode,
                preRollDroppedOnFallback = droppedPreRoll
            )
        }
    }

    private suspend fun runSingleAttempt(
        useOnDevice: Boolean,
        localeBcp47: String,
        onPartialResult: (String) -> Unit,
        onRmsChangedDb: (Float) -> Unit,
        onReadyForSpeech: () -> Unit,
        audioSourcePipe: ParcelFileDescriptor?,
        preRollPcm16: ShortArray,
        onCaptureTelemetry: (AudioCaptureTelemetry) -> Unit
    ): AsrAttemptResult = coroutineScope {
        var source: MicrophonePcmSource? = null
        var writer: Job? = null
        var systemLease: AudioSessionLease? = null
        try {
            // The direct on-device recognizer mic path can return NO_MATCH on OEM devices.
            // Own capture explicitly via AudioSessionManager; external test pipes retain their paths.
            if (useOnDevice && audioSourcePipe == null) {
                withContext(NonCancellable + Dispatchers.IO) {
                    val ownedSource = MicrophonePcmSource.open(
                        context = context,
                        audioSessionManager = audioSessionManager,
                        preRollPcm16 = preRollPcm16
                    )
                    source = ownedSource
                    activeMicSource = ownedSource
                }
                currentCoroutineContext().ensureActive()
                val owned = source!!
                writer = launch(Dispatchers.IO) {
                    owned.stream(
                        onLevel = onRmsChangedDb,
                        onTelemetry = onCaptureTelemetry
                    )
                }
            } else if (!useOnDevice && audioSourcePipe == null) {
                withContext(NonCancellable) {
                    systemLease = audioSessionManager.acquire(
                        role = AudioClientRole.ASR_CAPTURE,
                        ownerTag = "LiveAsrSystemRecognizer"
                    ) { revokedId ->
                        attemptSeq.incrementAndGet()
                        activeDeferred?.let { def ->
                            if (!def.isCompleted) {
                                def.complete(
                                    AsrAttemptResult(
                                        outcome = AsrRecognitionOutcome(null, false, null)
                                    )
                                )
                            }
                        }
                        withContext(Dispatchers.Main) {
                            runCatching { activeRecognizer?.cancel() }
                        }
                        audioSessionManager.release(revokedId)
                    }
                }
                currentCoroutineContext().ensureActive()
            }
            runRecognizerAttempt(
                useOnDevice = useOnDevice,
                localeBcp47 = localeBcp47,
                onPartialResult = onPartialResult,
                onRmsChangedDb = onRmsChangedDb,
                onReadyForSpeech = onReadyForSpeech,
                audioSourcePipe = source?.readFd ?: audioSourcePipe
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            SafeLog.w(TAG, "Recognition startup failed: ${error.message}")
            AsrAttemptResult(
                outcome = AsrRecognitionOutcome(null, useOnDevice, "Unable to start speech recognition: ${error.message}"),
                errorCode = SpeechRecognizer.ERROR_AUDIO
            )
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                activeMicSource = null
                source?.finish()
                source?.closePipe()
                withTimeoutOrNull(1_500L) {
                    writer?.cancel()
                    writer?.join()
                }
                source?.release()
                systemLease?.let { audioSessionManager.release(it.sessionId) }
            }
        }
    }

    private suspend fun runRecognizerAttempt(
        useOnDevice: Boolean,
        localeBcp47: String,
        onPartialResult: (String) -> Unit,
        onRmsChangedDb: (Float) -> Unit,
        onReadyForSpeech: () -> Unit,
        audioSourcePipe: ParcelFileDescriptor?
    ): AsrAttemptResult {
        val myAttemptId = attemptSeq.incrementAndGet()
        val attemptStartMs = SystemClock.elapsedRealtime()
        val deferred = CompletableDeferred<AsrAttemptResult>()
        val readySignal = CompletableDeferred<Boolean>()
        activeDeferred = deferred
        activeReadySignal = readySignal
        activeLastPartial = ""
        sawSpeechStart.set(false)
        readyAtElapsedMs.set(0L)
        usingOnDevice = useOnDevice

        var lastPartialText = ""
        var lastSegmentText = ""

        try {
            withContext(Dispatchers.Main) {
                runCatching { activeRecognizer?.destroy() }
                val recognizer = if (useOnDevice) {
                    check(SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) { "On-device recognition became unavailable" }
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                } else {
                    usingOnDevice = false
                    SpeechRecognizer.createSpeechRecognizer(context)
                }
                activeRecognizer = recognizer

                recognizer.setRecognitionListener(object : RecognitionListener {
                    private fun isCurrentAttempt(): Boolean {
                        val current = attemptSeq.get() == myAttemptId
                        if (!current) {
                            audioSessionManager.recordStaleCallbackDropped()
                        }
                        return current
                    }

                    override fun onReadyForSpeech(params: Bundle?) {
                        if (!isCurrentAttempt()) return
                        val now = SystemClock.elapsedRealtime()
                        readyAtElapsedMs.set(now)
                        if (!readySignal.isCompleted) readySignal.complete(true)
                        SafeLog.d(
                            TAG,
                            "ASR ready (onDevice=$usingOnDevice, locale=$localeBcp47, startupMs=${now - attemptStartMs})"
                        )
                        onReadyForSpeech()
                    }

                    override fun onBeginningOfSpeech() {
                        if (!isCurrentAttempt()) return
                        sawSpeechStart.set(true)
                        SafeLog.d(TAG, "ASR beginning of speech (onDevice=$usingOnDevice)")
                    }

                    override fun onRmsChanged(rmsdB: Float) {
                        if (!isCurrentAttempt()) return
                        if (activeMicSource == null) onRmsChangedDb(rmsdB)
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {}

                    override fun onEndOfSpeech() {
                        if (!isCurrentAttempt()) return
                        // External PCM input needs EOF to finalize this single turn.
                        activeMicSource?.finish()
                        SafeLog.d(
                            TAG,
                            "ASR end of speech (onDevice=$usingOnDevice, hasPartial=${lastPartialText.isNotBlank()})"
                        )
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (!isCurrentAttempt()) return
                        val text = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull { it.isNotBlank() }
                            ?.trim()
                            .orEmpty()
                        if (text.isNotBlank()) {
                            lastPartialText = text
                            activeLastPartial = text
                            onPartialResult(text)
                        }
                    }

                    override fun onSegmentResults(segmentResults: Bundle) {
                        if (!isCurrentAttempt()) return
                        val text = segmentResults
                            .getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull { it.isNotBlank() }
                            ?.trim()
                            .orEmpty()
                        if (text.isNotBlank()) {
                            lastSegmentText = AsrAttemptPolicy.mergeSegmentText(lastSegmentText, text)
                            activeLastPartial = lastSegmentText
                            onPartialResult(lastSegmentText)
                        }
                    }

                    override fun onEndOfSegmentedSession() {
                        if (!isCurrentAttempt()) return
                        val resolved = AsrAttemptPolicy.resolveResultsText(null, lastSegmentText, lastPartialText)
                        SafeLog.d(
                            TAG,
                            "ASR segmented session ended (onDevice=$usingOnDevice, recoveredLen=${resolved?.length ?: 0})"
                        )
                        if (!readySignal.isCompleted) readySignal.complete(false)
                        if (!deferred.isCompleted) {
                            val now = SystemClock.elapsedRealtime()
                            val readyAt = readyAtElapsedMs.get()
                            deferred.complete(
                                AsrAttemptResult(
                                    outcome = AsrRecognitionOutcome(
                                        text = resolved,
                                        usedOnDevice = usingOnDevice,
                                        errorMessage = if (resolved == null) "Didn't catch any speech" else null
                                    ),
                                    readyReached = readyAt > 0L,
                                    sawSpeechStart = sawSpeechStart.get(),
                                    elapsedSinceStartMs = now - attemptStartMs,
                                    elapsedSinceReadyMs = if (readyAt > 0L) now - readyAt else 0L
                                )
                            )
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        if (!isCurrentAttempt()) return
                        val bundleList = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val resolved = AsrAttemptPolicy.resolveResultsText(bundleList, lastSegmentText, lastPartialText)
                        SafeLog.d(
                            TAG,
                            "ASR onResults (onDevice=$usingOnDevice, bundleSize=${bundleList?.size ?: 0}, " +
                                "resolvedLen=${resolved?.length ?: 0}, usedPartialFallback=${bundleList.isNullOrEmpty() && resolved != null})"
                        )
                        if (!readySignal.isCompleted) readySignal.complete(false)
                        if (!deferred.isCompleted) {
                            val now = SystemClock.elapsedRealtime()
                            val readyAt = readyAtElapsedMs.get()
                            deferred.complete(
                                AsrAttemptResult(
                                    outcome = AsrRecognitionOutcome(
                                        text = resolved,
                                        usedOnDevice = usingOnDevice,
                                        errorMessage = if (resolved == null) "Didn't catch any speech" else null
                                    ),
                                    readyReached = readyAt > 0L,
                                    sawSpeechStart = sawSpeechStart.get(),
                                    elapsedSinceStartMs = now - attemptStartMs,
                                    elapsedSinceReadyMs = if (readyAt > 0L) now - readyAt else 0L
                                )
                            )
                        }
                    }

                    override fun onError(error: Int) {
                        if (!isCurrentAttempt()) return
                        val now = SystemClock.elapsedRealtime()
                        val readyAt = readyAtElapsedMs.get()
                        val fallbackText = AsrAttemptPolicy.resolveErrorFallback(
                            errorCode = error,
                            lastSegmentText = lastSegmentText,
                            lastPartialText = lastPartialText
                        )
                        val message = if (fallbackText != null) null else mapSpeechError(error)
                        SafeLog.w(
                            TAG,
                            "ASR onError (onDevice=$usingOnDevice, code=$error, msg=$message, " +
                                "ready=${readyAt > 0L}, sawSpeech=${sawSpeechStart.get()}, " +
                                "elapsedMs=${now - attemptStartMs}, fallbackLen=${fallbackText?.length ?: 0})"
                        )
                        if (!readySignal.isCompleted) readySignal.complete(false)
                        if (!deferred.isCompleted) {
                            deferred.complete(
                                AsrAttemptResult(
                                    outcome = AsrRecognitionOutcome(
                                        text = fallbackText,
                                        usedOnDevice = usingOnDevice,
                                        errorMessage = message,
                                        errorCode = error
                                    ),
                                    errorCode = error,
                                    readyReached = readyAt > 0L,
                                    sawSpeechStart = sawSpeechStart.get(),
                                    elapsedSinceStartMs = now - attemptStartMs,
                                    elapsedSinceReadyMs = if (readyAt > 0L) now - readyAt else 0L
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
                    putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    if (usingOnDevice) {
                        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    }
                    if (audioSourcePipe != null) {
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, audioSourcePipe)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16_000)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        putExtra(
                            RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING,
                            android.media.AudioFormat.ENCODING_PCM_16BIT
                        )
                    }
                }
                recognizer.startListening(intent)
            }

            return withTimeoutOrNull(30_000L) { deferred.await() }
                ?: run {
                    val now = SystemClock.elapsedRealtime()
                    val readyAt = readyAtElapsedMs.get()
                    val fallback = AsrAttemptPolicy.resolveResultsText(null, lastSegmentText, lastPartialText)
                    AsrAttemptResult(
                        outcome = AsrRecognitionOutcome(
                            text = fallback,
                            usedOnDevice = usingOnDevice,
                            errorMessage = if (fallback == null) "Speech recognition timed out." else null
                        ),
                        errorCode = SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                        readyReached = readyAt > 0L,
                        sawSpeechStart = sawSpeechStart.get(),
                        elapsedSinceStartMs = now - attemptStartMs,
                        elapsedSinceReadyMs = if (readyAt > 0L) now - readyAt else 0L
                    )
                }
        } finally {
            attemptSeq.compareAndSet(myAttemptId, myAttemptId + 1)
            if (!readySignal.isCompleted) readySignal.complete(false)
            withContext(NonCancellable + Dispatchers.Main) {
                runCatching { activeRecognizer?.destroy() }
                activeRecognizer = null
                activeDeferred = null
                activeReadySignal = null
            }
        }
    }

    suspend fun finishListening() {
        // A release can arrive while locale probing or recorder setup is still running.
        val deferred = withTimeoutOrNull(1_200L) {
            while (activeDeferred == null || activeDeferred?.isCompleted == true) delay(10L)
            activeDeferred
        } ?: return
        finishRequested.set(true)
        if (deferred.isCompleted) return

        val readySignal = activeReadySignal
        if (readySignal != null && !readySignal.isCompleted) {
            withTimeoutOrNull(1_200L) { readySignal.await() }
        }
        if (deferred.isCompleted || turnCancelled.get()) return

        val readyAt = readyAtElapsedMs.get()
        if (readyAt > 0L) {
            val sinceReady = SystemClock.elapsedRealtime() - readyAt
            val minActiveMs = if (hasHeardSpeech()) 120L else 200L
            val tailWaitMs = if (hasHeardSpeech()) {
                120L
            } else {
                (minActiveMs - sinceReady).coerceAtLeast(80L)
            }
            delay(tailWaitMs)
        }
        if (deferred.isCompleted || turnCancelled.get()) return

        activeMicSource?.finish()
        withContext(Dispatchers.Main) {
            SafeLog.d(TAG, "ASR stopListening() (hasHeardSpeech=${hasHeardSpeech()})")
            runCatching { activeRecognizer?.stopListening() }
        }
    }

    suspend fun cancel() {
        turnCancelled.set(true)
        attemptSeq.incrementAndGet()
        activeMicSource?.finish()
        activeMicSource?.closePipe()
        activeReadySignal?.let { ready ->
            if (!ready.isCompleted) ready.complete(false)
        }
        activeDeferred?.let { def ->
            if (!def.isCompleted) {
                def.complete(
                    AsrAttemptResult(
                        outcome = AsrRecognitionOutcome(
                            text = null,
                            usedOnDevice = usingOnDevice,
                            errorMessage = null
                        )
                    )
                )
            }
        }
        withContext(Dispatchers.Main) {
            runCatching { activeRecognizer?.cancel() }
            runCatching { activeRecognizer?.destroy() }
            activeRecognizer = null
            activeDeferred = null
            activeReadySignal = null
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
