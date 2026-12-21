package com.friday.assistant.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Process
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.friday.assistant.core.audio.AudioClientRole
import com.friday.assistant.core.audio.AudioSessionManager
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.providers.PcmResampler
import com.friday.assistant.wake.PcmAudioMath
import com.friday.assistant.wake.SherpaSileroVad
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns microphone capture for both single-turn ASR (with pre-roll continuity and wake prefix stripping)
 * and full-duplex VOICE_COMMUNICATION streaming + AEC + Silero VAD barge-in + endpoint detection (§8.2, §8.4, §8.6).
 */
class SpeechInputEngine(
    private val context: Context,
    private val liveAsrSession: LiveAsrSession,
    private val sileroVad: SherpaSileroVad,
    private val audioSessionManager: AudioSessionManager,
    private val audioRoutingMonitor: AudioRoutingMonitor,
    private val stateMachine: VoiceStateMachine,
    private val bargeInDetector: BargeInDetector = BargeInDetector(),
    private val speechEndpointDetector: SpeechEndpointDetector = SpeechEndpointDetector()
) {
    private val sessionAudioMutex = Mutex()
    private val micHeldByAsr = AtomicBoolean(false)

    @Volatile
    private var captureJob: Job? = null

    @Volatile
    private var activeCaptureAudioRecord: AudioRecord? = null

    @Volatile
    private var captureStopRequested: Boolean = false

    fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun hasHeardAsrSpeech(): Boolean = liveAsrSession.hasHeardSpeech()

    fun isMicHeldByAsr(): Boolean = micHeldByAsr.get()

    suspend fun prewarmLocale(localeBcp47: String) {
        liveAsrSession.prewarmLocale(localeBcp47)
    }

    suspend fun recognizeAsrTurn(
        turnId: Long,
        localeBcp47: String,
        preRollPcm16: ShortArray = ShortArray(0),
        stripWakePrefix: Boolean = false,
        expectedWakePhrase: String? = null,
        offlineOnly: Boolean = false,
        onPartialResult: (String) -> Unit,
        onRmsChangedDb: (Float) -> Unit,
        onReadyForSpeech: () -> Unit,
        onCaptureTelemetry: (AudioCaptureTelemetry) -> Unit
    ): AsrRecognitionOutcome {
        stateMachine.updateCaptureState(AudioCaptureState.STREAMING_ASR, expectedTurnId = turnId)
        val outcome = liveAsrSession.recognizeSingleTurn(
            localeBcp47 = localeBcp47,
            offlineOnly = offlineOnly,
            onPartialResult = { rawPartial ->
                val cleaned = if (stripWakePrefix) {
                    WakePhrasePrefixStripper.stripIfFollowedByCommand(rawPartial, expectedWakePhrase)
                } else {
                    rawPartial
                }
                if (cleaned.isNotBlank()) onPartialResult(cleaned)
            },
            onRmsChangedDb = onRmsChangedDb,
            onReadyForSpeech = onReadyForSpeech,
            preRollPcm16 = preRollPcm16,
            onCaptureTelemetry = onCaptureTelemetry
        )
        stateMachine.updateCaptureState(AudioCaptureState.IDLE, expectedTurnId = turnId)
        val cleanedFinal = outcome.text?.let { raw ->
            if (stripWakePrefix) {
                WakePhrasePrefixStripper.stripIfFollowedByCommand(raw, expectedWakePhrase)
            } else {
                raw
            }
        }
        return outcome.copy(text = cleanedFinal)
    }

    suspend fun finishAsrListening() {
        liveAsrSession.finishListening()
    }

    suspend fun cancelAsrTurn() {
        runCatching { liveAsrSession.cancel() }
    }

    suspend fun <T> withCleanMicForAsr(
        isSessionActive: () -> Boolean,
        isRestProvider: () -> Boolean,
        sessionPreviousAudioMode: Int,
        sessionFocusRequest: AudioFocusRequest?,
        onRestoreCapture: () -> Unit,
        block: suspend () -> T
    ): T {
        val audioManager = context.getSystemService(AudioManager::class.java)
        var enteredBluetoothModeForAsr = false
        val hadSessionAudio = sessionAudioMutex.withLock {
            micHeldByAsr.set(true)
            val wasActive = isSessionActive()
            if (captureJob != null) {
                stopAndAwaitCaptureLocked()
            }
            if (wasActive) {
                val hasBluetoothMic = audioManager.availableCommunicationDevices.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                if (hasBluetoothMic) {
                    runCatching {
                        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                        audioRoutingMonitor.routePreferredCommunicationDevice()
                        enteredBluetoothModeForAsr = true
                    }
                } else {
                    runCatching { audioManager.clearCommunicationDevice() }
                    runCatching { audioManager.mode = sessionPreviousAudioMode }
                }
                sessionFocusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
            }
            wasActive
        }
        return try {
            block()
        } finally {
            withContext(NonCancellable) {
                sessionAudioMutex.withLock {
                    micHeldByAsr.set(false)
                    if (hadSessionAudio && isSessionActive() && !isRestProvider() &&
                        !AudioRoutingMonitor.isTelephonyMode(audioManager.mode)
                    ) {
                        runCatching {
                            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                            audioRoutingMonitor.routePreferredCommunicationDevice()
                            sessionFocusRequest?.let { audioManager.requestAudioFocus(it) }
                        }
                        if (hasRecordAudioPermission() && captureJob == null) {
                            onRestoreCapture()
                        }
                    } else if (enteredBluetoothModeForAsr &&
                        !AudioRoutingMonitor.isTelephonyMode(audioManager.mode)
                    ) {
                        // Do not leave a Bluetooth headset stuck in SCO call mode after a REST
                        // ASR turn completes or is interrupted.
                        runCatching { audioManager.clearCommunicationDevice() }
                        runCatching { audioManager.mode = sessionPreviousAudioMode }
                    }
                }
            }
        }
    }

    fun releaseAsrMicHold() {
        micHeldByAsr.set(false)
    }

    suspend fun startCaptureIfPermitted(
        scope: CoroutineScope,
        isSessionActive: () -> Boolean,
        isRestProvider: () -> Boolean,
        isStreamingLiveAudio: () -> Boolean,
        isAutoEndpointActive: () -> Boolean,
        isFromWakeHandover: () -> Boolean,
        isPlaybackActive: () -> Boolean,
        isTtsSpeaking: () -> Boolean,
        playbackStartedElapsedMs: () -> Long,
        onLiveAudioChunk: suspend (ByteArray, Int) -> Unit,
        onEndpointReached: () -> Unit,
        onBargeInTriggered: suspend () -> Unit,
        onLevelTelemetry: (rmsDbfs: Float, noiseFloorDbfs: Float, snrDb: Float) -> Unit,
        onRecordingTelemetry: (silenced: Boolean, deviceLabel: String?) -> Unit,
        onAecChanged: (Boolean) -> Unit
    ) {
        sessionAudioMutex.withLock {
            if (hasRecordAudioPermission() && !micHeldByAsr.get() && captureJob == null) {
                captureJob = scope.launch(Dispatchers.IO) {
                    runMicCaptureAndBargeInLoop(
                        isSessionActive = isSessionActive,
                        isRestProvider = isRestProvider,
                        isStreamingLiveAudio = isStreamingLiveAudio,
                        isAutoEndpointActive = isAutoEndpointActive,
                        isFromWakeHandover = isFromWakeHandover,
                        isPlaybackActive = isPlaybackActive,
                        isTtsSpeaking = isTtsSpeaking,
                        playbackStartedElapsedMs = playbackStartedElapsedMs,
                        onLiveAudioChunk = onLiveAudioChunk,
                        onEndpointReached = onEndpointReached,
                        onBargeInTriggered = onBargeInTriggered,
                        onLevelTelemetry = onLevelTelemetry,
                        onRecordingTelemetry = onRecordingTelemetry,
                        onAecChanged = onAecChanged
                    )
                }
            }
        }
    }

    suspend fun stopAndAwaitCapture() {
        sessionAudioMutex.withLock {
            stopAndAwaitCaptureLocked()
        }
    }

    private suspend fun stopAndAwaitCaptureLocked() {
        val job = captureJob
        captureJob = null
        captureStopRequested = true
        runCatching {
            val rec = activeCaptureAudioRecord
            if (rec?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                rec.stop()
            }
        }
        if (job != null) {
            job.cancel()
            withTimeoutOrNull(1_500L) { job.join() }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runMicCaptureAndBargeInLoop(
        isSessionActive: () -> Boolean,
        isRestProvider: () -> Boolean,
        isStreamingLiveAudio: () -> Boolean,
        isAutoEndpointActive: () -> Boolean,
        isFromWakeHandover: () -> Boolean,
        isPlaybackActive: () -> Boolean,
        isTtsSpeaking: () -> Boolean,
        playbackStartedElapsedMs: () -> Long,
        onLiveAudioChunk: suspend (ByteArray, Int) -> Unit,
        onEndpointReached: () -> Unit,
        onBargeInTriggered: suspend () -> Unit,
        onLevelTelemetry: (rmsDbfs: Float, noiseFloorDbfs: Float, snrDb: Float) -> Unit,
        onRecordingTelemetry: (silenced: Boolean, deviceLabel: String?) -> Unit,
        onAecChanged: (Boolean) -> Unit
    ) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        captureStopRequested = false
        bargeInDetector.reset()
        speechEndpointDetector.reset()

        val minBuf = AudioRecord.getMinBufferSize(
            CAPTURE_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val format = AudioFormat.Builder()
            .setSampleRate(CAPTURE_SAMPLE_RATE_HZ)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        var audioRecord: AudioRecord? = null
        var aec: AcousticEchoCanceler? = null
        var vadSession: SherpaSileroVad.Session? = null
        var recordingCallback: AudioManager.AudioRecordingCallback? = null
        var leaseId: Long? = null

        try {
            val acquiredLeaseId = withContext(NonCancellable) {
                val lease = audioSessionManager.acquire(
                    role = AudioClientRole.CONVERSATION_STREAM,
                    ownerTag = "SpeechInputEngineLoop"
                ) {
                    captureStopRequested = true
                    runCatching {
                        val rec = activeCaptureAudioRecord
                        if (rec?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            rec.stop()
                        }
                    }
                }
                leaseId = lease.sessionId
                lease.sessionId
            }
            if (captureStopRequested || !currentCoroutineContext().isActive) return

            audioRecord = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(format)
                .setBufferSizeInBytes((minBuf * 2).coerceAtLeast(VAD_WINDOW_SIZE * 2 * 4))
                .build()

            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                SafeLog.e(TAG, "VOICE_COMMUNICATION AudioRecord failed to initialize")
                return
            }
            activeCaptureAudioRecord = audioRecord

            val sessionIdForCb = acquiredLeaseId
            val clientAudioSessionId = audioRecord.audioSessionId
            recordingCallback = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                    if (captureStopRequested || !audioSessionManager.isLeaseActive(sessionIdForCb)) {
                        audioSessionManager.recordStaleCallbackDropped()
                        return
                    }
                    val mine = configs.firstOrNull {
                        it.clientAudioSessionId == clientAudioSessionId
                    } ?: return
                    val silenced = mine.isClientSilenced
                    val dev = mine.audioDevice?.let { "${it.productName} (type=${it.type})" }
                    if (silenced) {
                        stateMachine.updateCaptureState(AudioCaptureState.SILENCED_BY_POLICY)
                    }
                    onRecordingTelemetry(silenced, dev)
                }
            }
            runCatching {
                audioRecord.registerAudioRecordingCallback({ it.run() }, recordingCallback)
            }

            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(audioRecord.audioSessionId)
                if (aec != null) {
                    aec.enabled = true
                    onAecChanged(aec.enabled)
                }
            }

            vadSession = sileroVad.createSession(threshold = 0.55f)
            audioRecord.startRecording()

            val windowShorts = ShortArray(VAD_WINDOW_SIZE)
            var noiseFloorDbfs = -68.0f
            var levelThrottleCounter = 0
            var playbackLogCounter = 0
            var wasStreamingPtt = false

            while (currentCoroutineContext().isActive && isSessionActive() && !captureStopRequested) {
                val pauseForAsr = micHeldByAsr.get() ||
                    (isRestProvider() && !isTtsSpeaking())
                if (pauseForAsr) {
                    if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        runCatching { audioRecord.stop() }
                    }
                    delay(30L)
                    continue
                } else if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    runCatching { audioRecord.startRecording() }
                }

                val read = audioRecord.read(windowShorts, 0, windowShorts.size, AudioRecord.READ_BLOCKING)
                if (read < 0) {
                    if (read == AudioRecord.ERROR_DEAD_OBJECT) {
                        audioSessionManager.recordDeadObjectRecovery()
                        SafeLog.w(TAG, "Barge-in AudioRecord ERROR_DEAD_OBJECT; exiting capture loop")
                        stateMachine.updateCaptureState(AudioCaptureState.RECOVERING)
                        break
                    }
                    delay(10L)
                    continue
                }
                if (read != VAD_WINDOW_SIZE) {
                    delay(10L)
                    continue
                }

                val isStreamingPtt = isStreamingLiveAudio() && !isRestProvider()
                val isSpeakingNow = isPlaybackActive() || isTtsSpeaking()
                val rms = PcmAudioMath.computeRmsDbfs(windowShorts, read)
                if (!isSpeakingNow) {
                    val alpha = if (rms < noiseFloorDbfs) 0.12f else 0.015f
                    noiseFloorDbfs = (noiseFloorDbfs + (rms - noiseFloorDbfs) * alpha).coerceIn(-82f, -38f)
                }
                val snrDb = (rms - noiseFloorDbfs).coerceAtLeast(0f)

                if (isStreamingPtt && !wasStreamingPtt) {
                    speechEndpointDetector.reset()
                    stateMachine.updateCaptureState(AudioCaptureState.STREAMING_LIVE)
                }
                wasStreamingPtt = isStreamingPtt

                if (isStreamingPtt) {
                    val bytes = PcmResampler.shortsToBytes(windowShorts, read)
                    onLiveAudioChunk(bytes, CAPTURE_SAMPLE_RATE_HZ)
                    levelThrottleCounter++
                    if (levelThrottleCounter % 2 == 0) {
                        onLevelTelemetry(rms, noiseFloorDbfs, snrDb)
                    }
                    if (isAutoEndpointActive()) {
                        val floats = PcmAudioMath.pcm16ToFloat(windowShorts, read)
                        val prob = vadSession.computeProbability(floats)
                        val sig = speechEndpointDetector.processFrame(
                            vadProbability = prob,
                            snrDb = snrDb,
                            fromWakeHandover = isFromWakeHandover()
                        )
                        if (sig == SpeechEndpointDetector.Signal.ENDPOINT_REACHED) {
                            speechEndpointDetector.reset()
                            onEndpointReached()
                        }
                    }
                }

                if (isSpeakingNow && !isStreamingPtt) {
                    val playStart = playbackStartedElapsedMs()
                    val elapsedSincePlay = if (playStart > 0L) {
                        SystemClock.elapsedRealtime() - playStart
                    } else {
                        0L
                    }
                    val floats = PcmAudioMath.pcm16ToFloat(windowShorts, read)
                    val prob = vadSession.computeProbability(floats)
                    val aecActive = aec?.enabled == true
                    playbackLogCounter++
                    if (playbackLogCounter % 15 == 1) {
                        SafeLog.d(
                            TAG,
                            "Playback mic telemetry: rms=${"%.1f".format(rms)} dBFS, floor=${"%.1f".format(noiseFloorDbfs)}, " +
                                "snr=${"%.1f".format(snrDb)} dB, vadProb=${"%.3f".format(prob)}, aec=$aecActive, tts=${isTtsSpeaking()}"
                        )
                    }
                    val triggered = bargeInDetector.evaluateFrame(
                        isPlaybackActive = isSpeakingNow,
                        elapsedSincePlaybackStartMs = elapsedSincePlay,
                        vadProbability = prob,
                        rmsDbfs = rms,
                        snrDb = snrDb,
                        aecEnabled = aecActive,
                        isTtsPlayback = isTtsSpeaking()
                    )
                    if (triggered) {
                        SafeLog.i(
                            TAG,
                            "Speaker barge-in triggered (VAD prob=$prob, rms=${"%.1f".format(rms)} dBFS, tts=${isTtsSpeaking()})"
                        )
                        onBargeInTriggered()
                    }
                } else {
                    bargeInDetector.reset()
                    playbackLogCounter = 0
                }
            }
        } catch (t: Throwable) {
            if (t !is CancellationException) {
                SafeLog.e(TAG, "Capture/barge-in loop error", t)
            }
        } finally {
            activeCaptureAudioRecord = null
            recordingCallback?.let { cb ->
                runCatching { audioRecord?.unregisterAudioRecordingCallback(cb) }
            }
            runCatching { aec?.release() }
            runCatching {
                if (audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
                audioRecord?.release()
            }
            runCatching { vadSession?.close() }
            leaseId?.let { audioSessionManager.release(it) }
            stateMachine.updateCaptureState(AudioCaptureState.IDLE)
        }
    }

    /**
     * Lightweight, bounded local TTS interruption listener (D-10) so users can barge in
     * over local fast-path and offline responses without an active cloud session.
     * Caller cancels the coroutine as soon as TTS finishes.
     */
    @SuppressLint("MissingPermission")
    suspend fun monitorLocalTtsBargeIn(
        isTtsSpeaking: () -> Boolean,
        playbackStartedElapsedMs: () -> Long,
        onBargeInTriggered: suspend () -> Unit
    ) = withContext(Dispatchers.IO) {
        if (!hasRecordAudioPermission() || micHeldByAsr.get()) return@withContext
        val audioManager = context.getSystemService(AudioManager::class.java)
        if (AudioRoutingMonitor.isTelephonyMode(audioManager.mode)) return@withContext

        val minBuf = AudioRecord.getMinBufferSize(
            CAPTURE_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return@withContext

        val format = AudioFormat.Builder()
            .setSampleRate(CAPTURE_SAMPLE_RATE_HZ)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        var audioRecord: AudioRecord? = null
        var aec: AcousticEchoCanceler? = null
        var vadSession: SherpaSileroVad.Session? = null
        var leaseId: Long? = null
        val stopFlag = AtomicBoolean(false)
        val localDetector = BargeInDetector()

        try {
            val lease = withContext(NonCancellable) {
                audioSessionManager.acquire(
                    role = AudioClientRole.CONVERSATION_STREAM,
                    ownerTag = "LocalTtsBargeIn"
                ) {
                    stopFlag.set(true)
                    runCatching {
                        if (audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            audioRecord?.stop()
                        }
                    }
                }
            }
            leaseId = lease.sessionId
            if (!currentCoroutineContext().isActive || stopFlag.get()) return@withContext

            audioRecord = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(format)
                .setBufferSizeInBytes((minBuf * 2).coerceAtLeast(VAD_WINDOW_SIZE * 2 * 4))
                .build()
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) return@withContext

            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(audioRecord.audioSessionId)?.also { it.enabled = true }
            }
            vadSession = sileroVad.createSession(threshold = 0.55f)
            audioRecord.startRecording()

            val window = ShortArray(VAD_WINDOW_SIZE)
            val noiseFloorDbfs = -68.0f
            while (currentCoroutineContext().isActive && !stopFlag.get()) {
                val read = audioRecord.read(window, 0, window.size, AudioRecord.READ_BLOCKING)
                if (read < 0) {
                    if (read == AudioRecord.ERROR_DEAD_OBJECT) audioSessionManager.recordDeadObjectRecovery()
                    break
                }
                if (read != VAD_WINDOW_SIZE) continue
                if (!isTtsSpeaking()) {
                    localDetector.reset()
                    continue
                }
                val rms = PcmAudioMath.computeRmsDbfs(window, read)
                val snrDb = (rms - noiseFloorDbfs).coerceAtLeast(0f)
                val playStart = playbackStartedElapsedMs()
                val elapsed = if (playStart > 0L) SystemClock.elapsedRealtime() - playStart else 0L
                val prob = vadSession.computeProbability(PcmAudioMath.pcm16ToFloat(window, read))
                if (localDetector.evaluateFrame(
                        isPlaybackActive = true,
                        elapsedSincePlaybackStartMs = elapsed,
                        vadProbability = prob,
                        rmsDbfs = rms,
                        snrDb = snrDb,
                        aecEnabled = aec?.enabled == true,
                        isTtsPlayback = true
                    )
                ) {
                    SafeLog.i(TAG, "Local TTS barge-in triggered (VAD=$prob, rms=${"%.1f".format(rms)} dBFS)")
                    onBargeInTriggered()
                    break
                }
            }
        } catch (_: CancellationException) {
            // Normal exit when TTS completes
        } catch (t: Throwable) {
            SafeLog.w(TAG, "Local TTS barge-in monitor stopped: ${t.message}")
        } finally {
            withContext(NonCancellable) {
                runCatching { aec?.release() }
                runCatching {
                    if (audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        audioRecord.stop()
                    }
                    audioRecord?.release()
                }
                runCatching { vadSession?.close() }
                leaseId?.let { audioSessionManager.release(it) }
            }
        }
    }

    companion object {
        private const val TAG = "SpeechInputEngine"
        private const val CAPTURE_SAMPLE_RATE_HZ = 16_000
        private const val VAD_WINDOW_SIZE = 512
    }
}
