package com.friday.assistant.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Process
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.metrics.LatencyStage
import com.friday.assistant.core.metrics.LatencyTracker
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.providers.FailoverProviderCoordinator
import com.friday.assistant.providers.LiveSessionOptions
import com.friday.assistant.providers.PcmResampler
import com.friday.assistant.providers.ProviderEvent
import com.friday.assistant.settings.FridaySettings
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.ProviderType
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.wake.PcmAudioMath
import com.friday.assistant.wake.SherpaSileroVad
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

data class ConversationMessage(
    val id: String = UUID.randomUUID().toString(),
    val isUser: Boolean,
    val text: String,
    val isStreaming: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

data class ConversationUiState(
    val voiceState: VoiceState = VoiceState.IDLE,
    val isSessionActive: Boolean = false,
    val isPushToTalkActive: Boolean = false,
    val activeProviderName: String? = null,
    val activeProviderModel: String? = null,
    val activeProviderType: ProviderType? = null,
    val failoverBanner: String? = null,
    val errorBanner: String? = null,
    val statusNote: String? = null,
    val messages: List<ConversationMessage> = emptyList(),
    val inputLevelDbfs: Float = -90f,
    val lastFirstAudioLatencyMs: Long? = null,
    val aecActive: Boolean = false
)

/**
 * Orchestrates Phase 2 Push-to-Talk & text voice conversations with:
 * - Warm WebSocket/REST session lifecycle (auto-disconnects at 90s idle < 120s Gemini limit)
 * - MODE_IN_COMMUNICATION + speaker/headset routing + AcousticEchoCanceler
 * - Silero VAD full-duplex speaker barge-in (threshold 0.65f, 2 consecutive frames)
 * - Automatic failover across Gemini Live, OpenAI Realtime, and OpenAI-compatible Text (+ ASR/TTS)
 */
@Singleton
class VoiceConversationController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val coordinator: FailoverProviderCoordinator,
    private val settingsRepository: SettingsRepository,
    private val providerRepository: ProviderRepository,
    private val sileroVad: SherpaSileroVad,
    private val liveAsrSession: LiveAsrSession,
    private val ttsSpeechEngine: TtsSpeechEngine,
    private val latencyTracker: LatencyTracker,
    private val auditLogger: AuditLogger
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sessionMutex = Mutex()

    private val _uiState = MutableStateFlow(ConversationUiState())
    val uiState: StateFlow<ConversationUiState> = _uiState.asStateFlow()

    private var sessionJob: Job? = null
    private var captureJob: Job? = null
    private var playbackJob: Job? = null
    private var asrJob: Job? = null
    private var idleDisconnectJob: Job? = null

    private var playbackQueue = Channel<ByteArray>(Channel.UNLIMITED)
    private var audioTrackRef: AudioTrack? = null
    private var connectedSignal: CompletableDeferred<Boolean>? = null

    private val isPttStreaming = AtomicBoolean(false)
    private val serverTurnComplete = AtomicBoolean(false)
    private val ignoreCurrentTurnAudio = AtomicBoolean(false)
    private val pendingAudioChunks = AtomicInteger(0)
    private val writtenFrames = AtomicLong(0L)
    private val playbackStartedElapsedMs = AtomicLong(0L)
    private val endOfSpeechElapsedMs = AtomicLong(0L)
    private val firstResponseRecorded = AtomicBoolean(false)
    private val ttsBuffer = StringBuilder()

    fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    suspend fun startPushToTalk() {
        if (!hasRecordAudioPermission()) {
            _uiState.update {
                it.copy(errorBanner = "Microphone permission is required for Push-to-Talk.")
            }
            return
        }
        val audioManager = context.getSystemService(AudioManager::class.java)
        if (audioManager.mode == AudioManager.MODE_IN_CALL ||
            audioManager.mode == AudioManager.MODE_RINGTONE
        ) {
            _uiState.update {
                it.copy(errorBanner = "Telephony call active; Friday will not interfere with call audio.")
            }
            return
        }

        // Barge-in if Friday was currently speaking when user pressed PTT
        if (_uiState.value.voiceState == VoiceState.SPEAKING) {
            interruptPlaybackInternal(notifyProvider = true)
        }
        ignoreCurrentTurnAudio.set(false)

        val ready = ensureActiveSessionConnected()
        if (!ready) return

        cancelIdleTimer()
        val providerType = _uiState.value.activeProviderType
        if (providerType == ProviderType.OPENAI_COMPATIBLE_TEXT) {
            startTextProviderAsrTurn()
        } else {
            isPttStreaming.set(true)
            _uiState.update {
                it.copy(
                    voiceState = VoiceState.LISTENING,
                    isPushToTalkActive = true,
                    errorBanner = null,
                    statusNote = "Listening (live audio)..."
                )
            }
        }
    }

    suspend fun stopPushToTalk() {
        if (!_uiState.value.isPushToTalkActive) return
        val providerType = _uiState.value.activeProviderType
        isPttStreaming.set(false)
        endOfSpeechElapsedMs.set(SystemClock.elapsedRealtime())
        firstResponseRecorded.set(false)

        if (providerType == ProviderType.OPENAI_COMPATIBLE_TEXT) {
            _uiState.update {
                it.copy(
                    isPushToTalkActive = false,
                    voiceState = VoiceState.THINKING,
                    statusNote = "Finalizing speech..."
                )
            }
            liveAsrSession.finishListening()
        } else {
            _uiState.update {
                it.copy(
                    isPushToTalkActive = false,
                    voiceState = VoiceState.THINKING,
                    inputLevelDbfs = -90f,
                    statusNote = "Waiting for response..."
                )
            }
            coordinator.finishUserAudioTurn()
        }
    }

    suspend fun sendTextPrompt(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return

        if (_uiState.value.voiceState == VoiceState.SPEAKING) {
            interruptPlaybackInternal(notifyProvider = true)
        }

        val ready = ensureActiveSessionConnected()
        if (!ready) return

        cancelIdleTimer()
        ignoreCurrentTurnAudio.set(false)
        appendOrUpdateTranscript(isUser = true, delta = clean, isFinal = true, replaceStreaming = false)
        endOfSpeechElapsedMs.set(SystemClock.elapsedRealtime())
        firstResponseRecorded.set(false)
        _uiState.update {
            it.copy(
                voiceState = VoiceState.THINKING,
                errorBanner = null,
                statusNote = "Thinking..."
            )
        }
        coordinator.sendUserText(clean)
    }

    suspend fun interrupt() {
        interruptPlaybackInternal(notifyProvider = true)
        if (_uiState.value.isPushToTalkActive) {
            isPttStreaming.set(false)
            liveAsrSession.cancel()
        }
        _uiState.update {
            it.copy(
                voiceState = VoiceState.IDLE,
                isPushToTalkActive = false,
                statusNote = "Interrupted"
            )
        }
        scheduleIdleDisconnect()
    }

    suspend fun endSession() {
        sessionMutex.withLock {
            endSessionLocked("Session ended")
        }
    }

    fun dismissErrorBanner() {
        _uiState.update { it.copy(errorBanner = null) }
    }

    fun dismissFailoverBanner() {
        _uiState.update { it.copy(failoverBanner = null) }
    }

    fun clearTranscript() {
        coordinator.clearConversationHistory()
        _uiState.update { it.copy(messages = emptyList(), lastFirstAudioLatencyMs = null) }
    }

    private suspend fun ensureActiveSessionConnected(): Boolean {
        val signal = sessionMutex.withLock {
            val active = _uiState.value.isSessionActive && sessionJob?.isActive == true
            if (active && connectedSignal?.isCompleted == true) {
                val ok = runCatching { connectedSignal?.await() }.getOrNull() == true
                if (ok) return@withLock null
            }
            if (sessionJob?.isActive == true && connectedSignal != null) {
                return@withLock connectedSignal
            }

            val enabledWithKeys = providerRepository.providerConfigs.first().any { it.enabled }
            if (!enabledWithKeys) {
                _uiState.update {
                    it.copy(errorBanner = "No enabled AI provider found. Enable or add a provider in Settings.")
                }
                return@withLock null
            }

            val settings = settingsRepository.settings.first()
            val newSignal = CompletableDeferred<Boolean>()
            connectedSignal = newSignal
            pendingAudioChunks.set(0)
            playbackQueue = Channel(Channel.UNLIMITED)

            _uiState.update {
                it.copy(
                    isSessionActive = true,
                    voiceState = VoiceState.THINKING,
                    errorBanner = null,
                    failoverBanner = null,
                    statusNote = "Connecting to AI provider..."
                )
            }

            sessionJob = scope.launch {
                runSessionLifecycle(settings, newSignal)
            }
            newSignal
        } ?: return _uiState.value.isSessionActive && connectedSignal?.isCompleted == true

        val connected = withTimeoutOrNull(30_000L) { signal.await() } ?: false
        if (!connected) {
            endSession()
        }
        return connected
    }

    private suspend fun runSessionLifecycle(
        settings: FridaySettings,
        readySignal: CompletableDeferred<Boolean>
    ) {
        val options = LiveSessionOptions(
            model = "",
            systemInstruction = buildSystemPrompt(settings),
            voiceName = settings.voiceName,
            languageBcp47 = settings.language.bcp47
        )

        var modeListener: AudioManager.OnModeChangedListener? = null
        val audioManager = context.getSystemService(AudioManager::class.java)
        val previousAudioMode = audioManager.mode
        var focusRequest: AudioFocusRequest? = null

        try {
            if (previousAudioMode == AudioManager.MODE_IN_CALL ||
                previousAudioMode == AudioManager.MODE_RINGTONE
            ) {
                _uiState.update {
                    it.copy(errorBanner = "Telephony call active (mode=$previousAudioMode); aborting audio session.")
                }
                readySignal.complete(false)
                return
            }

            // Setup communication audio output (plus full-duplex mic capture & AEC when permitted)
            val directExecutor = Executor { it.run() }
            modeListener = AudioManager.OnModeChangedListener { newMode ->
                if (newMode == AudioManager.MODE_IN_CALL || newMode == AudioManager.MODE_RINGTONE) {
                    SafeLog.w(TAG, "Telephony call preempted communication mode ($newMode)")
                    scope.launch { endSession() }
                }
            }
            audioManager.addOnModeChangedListener(directExecutor, modeListener)
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            routePreferredCommunicationDevice(audioManager)

            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS ||
                        change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                    ) {
                        scope.launch { interruptPlaybackInternal(notifyProvider = true) }
                    }
                }
                .build()
            audioManager.requestAudioFocus(focusRequest)

            playbackJob = scope.launch(Dispatchers.IO) {
                runAudioPlaybackLoop(attrs)
            }
            if (hasRecordAudioPermission()) {
                captureJob = scope.launch(Dispatchers.IO) {
                    runMicCaptureAndBargeInLoop()
                }
            }

            val ttsWatchJob = scope.launch {
                var wasTtsSpeaking = false
                ttsSpeechEngine.isSpeaking.collect { speaking ->
                    if (wasTtsSpeaking && !speaking &&
                        _uiState.value.activeProviderType == ProviderType.OPENAI_COMPATIBLE_TEXT &&
                        _uiState.value.voiceState == VoiceState.SPEAKING &&
                        !_uiState.value.isPushToTalkActive
                    ) {
                        _uiState.update { it.copy(voiceState = VoiceState.IDLE, statusNote = "Ready") }
                        scheduleIdleDisconnect()
                    }
                    wasTtsSpeaking = speaking
                }
            }

            try {
                coordinator.connect(options).collect { event ->
                    handleProviderEvent(event, settings, readySignal)
                }
            } finally {
                ttsWatchJob.cancel()
            }
        } catch (t: Throwable) {
            if (t !is CancellationException) {
                SafeLog.e(TAG, "Voice session error", t)
                _uiState.update {
                    it.copy(errorBanner = t.message ?: "Voice session error")
                }
            }
            if (!readySignal.isCompleted) readySignal.complete(false)
        } finally {
            isPttStreaming.set(false)
            runCatching { liveAsrSession.cancel() }
            ttsSpeechEngine.stop()
            runCatching { captureJob?.cancelAndJoin() }
            captureJob = null
            runCatching { playbackQueue.close() }
            runCatching { playbackJob?.cancelAndJoin() }
            playbackJob = null
            audioTrackRef = null
            cancelIdleTimer()

            modeListener?.let { runCatching { audioManager.removeOnModeChangedListener(it) } }
            focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
            runCatching { audioManager.clearCommunicationDevice() }
            runCatching { audioManager.mode = previousAudioMode }

            _uiState.update {
                it.copy(
                    isSessionActive = false,
                    isPushToTalkActive = false,
                    voiceState = VoiceState.IDLE,
                    activeProviderName = null,
                    activeProviderModel = null,
                    activeProviderType = null,
                    inputLevelDbfs = -90f,
                    aecActive = false
                )
            }
        }
    }

    private suspend fun handleProviderEvent(
        event: ProviderEvent,
        settings: FridaySettings,
        readySignal: CompletableDeferred<Boolean>
    ) {
        when (event) {
            is ProviderEvent.Connected -> {
                val active = coordinator.activeProvider.value
                if (!readySignal.isCompleted) readySignal.complete(true)
                _uiState.update {
                    it.copy(
                        activeProviderName = active?.name ?: coordinator.providerName,
                        activeProviderModel = active?.model,
                        activeProviderType = active?.type,
                        voiceState = if (it.isPushToTalkActive) VoiceState.LISTENING else VoiceState.IDLE,
                        statusNote = "Connected to ${active?.name ?: "Provider"}"
                    )
                }
                scheduleIdleDisconnect()
            }
            is ProviderEvent.FailoverOccurred -> {
                val notice = "Switched to ${event.toProviderName} (${event.fromProviderName} unavailable: ${event.reason})"
                _uiState.update {
                    it.copy(
                        failoverBanner = notice,
                        statusNote = notice
                    )
                }
                if (_uiState.value.activeProviderType == ProviderType.OPENAI_COMPATIBLE_TEXT) {
                    scope.launch {
                        ttsSpeechEngine.speak(
                            text = "Switched to ${event.toProviderName}.",
                            localeBcp47 = settings.language.bcp47,
                            speechRate = settings.speechRate
                        )
                    }
                }
            }
            is ProviderEvent.AudioChunk -> {
                if (ignoreCurrentTurnAudio.get()) {
                    return
                }
                cancelIdleTimer()
                serverTurnComplete.set(false)
                recordFirstResponseLatencyIfNeeded()
                val resampledPcm = if (event.sampleRateHz == OUTPUT_SAMPLE_RATE_HZ) {
                    event.pcm16Samples
                } else {
                    PcmResampler.resamplePcm16Bytes(
                        pcm16Bytes = event.pcm16Samples,
                        fromRateHz = event.sampleRateHz,
                        toRateHz = OUTPUT_SAMPLE_RATE_HZ
                    )
                }
                _uiState.update {
                    if (it.voiceState != VoiceState.SPEAKING) {
                        it.copy(voiceState = VoiceState.SPEAKING, statusNote = "Speaking...")
                    } else it
                }
                pendingAudioChunks.incrementAndGet()
                if (playbackQueue.trySend(resampledPcm).isFailure) {
                    pendingAudioChunks.decrementAndGet()
                }
            }
            is ProviderEvent.TranscriptDelta -> {
                cancelIdleTimer()
                if (!event.isUser) {
                    recordFirstResponseLatencyIfNeeded()
                }
                appendOrUpdateTranscript(
                    isUser = event.isUser,
                    delta = event.text,
                    isFinal = event.isFinal,
                    replaceStreaming = !event.isUser && event.isFinal &&
                        _uiState.value.activeProviderType != ProviderType.GEMINI_LIVE
                )
                if (!event.isUser &&
                    _uiState.value.activeProviderType == ProviderType.OPENAI_COMPATIBLE_TEXT
                ) {
                    handleTextProviderTtsChunk(event.text, event.isFinal, settings)
                }
            }
            is ProviderEvent.Interrupted -> {
                interruptPlaybackInternal(notifyProvider = false)
                _uiState.update {
                    it.copy(
                        voiceState = if (it.isPushToTalkActive) VoiceState.LISTENING else VoiceState.IDLE,
                        statusNote = "Barge-in detected"
                    )
                }
            }
            is ProviderEvent.TurnCompleted -> {
                serverTurnComplete.set(true)
                ignoreCurrentTurnAudio.set(false)
                finalizeStreamingAssistantMessage()
                if (_uiState.value.activeProviderType == ProviderType.OPENAI_COMPATIBLE_TEXT) {
                    flushRemainingTts(settings)
                    if (!ttsSpeechEngine.isSpeaking.value && ttsBuffer.isEmpty()) {
                        _uiState.update {
                            if (it.isPushToTalkActive) it
                            else it.copy(voiceState = VoiceState.IDLE, statusNote = "Ready")
                        }
                        scheduleIdleDisconnect()
                    }
                } else if (pendingAudioChunks.get() <= 0 && _uiState.value.voiceState != VoiceState.SPEAKING) {
                    _uiState.update {
                        if (it.isPushToTalkActive) it
                        else it.copy(voiceState = VoiceState.IDLE, statusNote = "Ready")
                    }
                    scheduleIdleDisconnect()
                }
            }
            is ProviderEvent.Error -> {
                SafeLog.w(TAG, "Provider event error: ${event.message}")
                _uiState.update {
                    it.copy(
                        errorBanner = event.message,
                        voiceState = VoiceState.IDLE
                    )
                }
                if (!event.recoverable && !readySignal.isCompleted) {
                    readySignal.complete(false)
                }
            }
            is ProviderEvent.Disconnected -> {
                if (!readySignal.isCompleted) readySignal.complete(false)
            }
            is ProviderEvent.SessionResumptionUpdated,
            is ProviderEvent.GoAwayReceived,
            is ProviderEvent.ToolCallRequested -> Unit
        }
    }

    private fun startTextProviderAsrTurn() {
        asrJob?.cancel()
        asrJob = scope.launch {
            val settings = settingsRepository.settings.first()
            _uiState.update {
                it.copy(
                    voiceState = VoiceState.LISTENING,
                    isPushToTalkActive = true,
                    errorBanner = null,
                    statusNote = "Listening (${settings.language.bcp47})..."
                )
            }
            val outcome = liveAsrSession.recognizeSingleTurn(
                localeBcp47 = settings.language.bcp47,
                onPartialResult = { partial ->
                    appendOrUpdateTranscript(
                        isUser = true,
                        delta = partial,
                        isFinal = false,
                        replaceStreaming = true
                    )
                },
                onRmsChangedDb = { rmsDb ->
                    _uiState.update { it.copy(inputLevelDbfs = rmsDb.coerceIn(-90f, 0f)) }
                }
            )
            _uiState.update { it.copy(isPushToTalkActive = false, inputLevelDbfs = -90f) }

            val finalText = outcome.text?.trim().orEmpty()
            if (finalText.isNotEmpty()) {
                appendOrUpdateTranscript(
                    isUser = true,
                    delta = finalText,
                    isFinal = true,
                    replaceStreaming = true
                )
                endOfSpeechElapsedMs.set(SystemClock.elapsedRealtime())
                firstResponseRecorded.set(false)
                _uiState.update {
                    it.copy(
                        voiceState = VoiceState.THINKING,
                        statusNote = if (outcome.usedOnDevice) {
                            "On-device ASR -> ${it.activeProviderName ?: "Text API"}"
                        } else {
                            "System ASR fallback -> ${it.activeProviderName ?: "Text API"}"
                        }
                    )
                }
                coordinator.sendUserText(finalText)
            } else {
                _uiState.update {
                    it.copy(
                        voiceState = VoiceState.IDLE,
                        errorBanner = outcome.errorMessage,
                        statusNote = "Ready"
                    )
                }
                scheduleIdleDisconnect()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runMicCaptureAndBargeInLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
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

        try {
            audioRecord = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(format)
                .setBufferSizeInBytes((minBuf * 2).coerceAtLeast(VAD_WINDOW_SIZE * 2 * 4))
                .build()

            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                SafeLog.e(TAG, "VOICE_COMMUNICATION AudioRecord failed to initialize")
                return
            }

            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(audioRecord.audioSessionId)
                if (aec != null) {
                    aec.enabled = true
                    _uiState.update { it.copy(aecActive = aec.enabled) }
                }
            }

            vadSession = sileroVad.createSession(threshold = BARGE_IN_VAD_THRESHOLD)
            audioRecord.startRecording()

            val windowShorts = ShortArray(VAD_WINDOW_SIZE)
            var consecutiveSpeechFrames = 0
            var levelThrottleCounter = 0
            var playbackLogCounter = 0

            while (scope.isActive && _uiState.value.isSessionActive) {
                val activeType = _uiState.value.activeProviderType
                if (activeType == ProviderType.OPENAI_COMPATIBLE_TEXT && !ttsSpeechEngine.isSpeaking.value) {
                    // Let SpeechRecognizer hold the mic when Text API is waiting for user ASR turn
                    delay(40L)
                    continue
                }

                val read = audioRecord.read(windowShorts, 0, windowShorts.size, AudioRecord.READ_BLOCKING)
                if (read != VAD_WINDOW_SIZE) {
                    delay(10L)
                    continue
                }

                val isStreamingPtt = isPttStreaming.get() && activeType != ProviderType.OPENAI_COMPATIBLE_TEXT
                val isSpeakingNow = _uiState.value.voiceState == VoiceState.SPEAKING || ttsSpeechEngine.isSpeaking.value

                if (isStreamingPtt) {
                    val bytes = PcmResampler.shortsToBytes(windowShorts, read)
                    coordinator.sendUserAudio(bytes, CAPTURE_SAMPLE_RATE_HZ)
                    levelThrottleCounter++
                    if (levelThrottleCounter % 2 == 0) {
                        val rms = PcmAudioMath.computeRmsDbfs(windowShorts, read)
                        _uiState.update { it.copy(inputLevelDbfs = rms) }
                    }
                }

                if (isSpeakingNow && !isStreamingPtt) {
                    val playStart = playbackStartedElapsedMs.get()
                    val trackPlaying = (audioTrackRef?.playState == AudioTrack.PLAYSTATE_PLAYING) ||
                        ttsSpeechEngine.isSpeaking.value
                    val elapsedSincePlay = if (playStart > 0L) {
                        SystemClock.elapsedRealtime() - playStart
                    } else {
                        0L
                    }
                    if (trackPlaying && elapsedSincePlay >= AEC_CONVERGENCE_MS) {
                        val rms = PcmAudioMath.computeRmsDbfs(windowShorts, read)
                        val floats = PcmAudioMath.pcm16ToFloat(windowShorts, read)
                        val prob = vadSession.computeProbability(floats)
                        playbackLogCounter++
                        if (playbackLogCounter % 15 == 1) {
                            SafeLog.d(
                                TAG,
                                "Playback mic telemetry: rms=${"%.1f".format(rms)} dBFS, vadProb=${"%.3f".format(prob)}, aec=${aec?.enabled == true}"
                            )
                        }
                        if (prob >= BARGE_IN_VAD_THRESHOLD && rms >= BARGE_IN_MIN_RMS_DBFS) {
                            consecutiveSpeechFrames++
                            if (consecutiveSpeechFrames >= BARGE_IN_CONSECUTIVE_FRAMES) {
                                consecutiveSpeechFrames = 0
                                SafeLog.i(
                                    TAG,
                                    "Speaker barge-in triggered (VAD prob=$prob, rms=${"%.1f".format(rms)} dBFS)"
                                )
                                interruptPlaybackInternal(notifyProvider = true)
                                _uiState.update {
                                    it.copy(
                                        voiceState = VoiceState.IDLE,
                                        statusNote = "Interrupted by your voice"
                                    )
                                }
                            }
                        } else {
                            consecutiveSpeechFrames = 0
                        }
                    } else {
                        consecutiveSpeechFrames = 0
                    }
                } else {
                    consecutiveSpeechFrames = 0
                    playbackLogCounter = 0
                }
            }
        } catch (t: Throwable) {
            if (t !is CancellationException) {
                SafeLog.e(TAG, "Capture/barge-in loop error", t)
            }
        } finally {
            runCatching { aec?.release() }
            runCatching {
                if (audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
                audioRecord?.release()
            }
            runCatching { vadSession?.close() }
        }
    }

    private suspend fun runAudioPlaybackLoop(attrs: AudioAttributes) {
        val minBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val format = AudioFormat.Builder()
            .setSampleRate(OUTPUT_SAMPLE_RATE_HZ)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes((minBuf * 2).coerceAtLeast(OUTPUT_SAMPLE_RATE_HZ))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        audioTrackRef = track
        writtenFrames.set(0L)

        var isPlaying = false
        var emptyStallMs = 0L

        try {
            while (scope.isActive) {
                if (!isPlaying) {
                    val firstChunk = playbackQueue.receiveCatching().getOrNull() ?: break
                    if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        track.play()
                        playbackStartedElapsedMs.set(SystemClock.elapsedRealtime())
                    }
                    isPlaying = true
                    emptyStallMs = 0L
                    writeAudioChunk(track, firstChunk)
                } else {
                    if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        isPlaying = false
                        emptyStallMs = 0L
                        continue
                    }
                    val polled = playbackQueue.tryReceive()
                    if (polled.isClosed) break
                    val nextNow = polled.getOrNull()
                    if (nextNow != null) {
                        emptyStallMs = 0L
                        writeAudioChunk(track, nextNow)
                        continue
                    }

                    delay(30L)
                    emptyStallMs += 30L

                    val afterDelay = playbackQueue.tryReceive()
                    if (afterDelay.isClosed) break
                    val nextChunk = afterDelay.getOrNull()
                    if (nextChunk != null) {
                        emptyStallMs = 0L
                        writeAudioChunk(track, nextChunk)
                        continue
                    }

                    val head = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    val target = writtenFrames.get()
                    val drained = head >= target
                    if (serverTurnComplete.get() && (drained || emptyStallMs >= 360L)) {
                        pauseAndFlushTrack(track)
                        isPlaying = false
                        emptyStallMs = 0L
                        if (_uiState.value.voiceState == VoiceState.SPEAKING &&
                            !_uiState.value.isPushToTalkActive
                        ) {
                            _uiState.update { it.copy(voiceState = VoiceState.IDLE, statusNote = "Ready") }
                            scheduleIdleDisconnect()
                        }
                    } else if (!serverTurnComplete.get() && emptyStallMs >= 900L && drained) {
                        // Pause cleanly between sparse streaming chunks so AudioTrack avoids underrun restarts
                        pauseAndFlushTrack(track)
                        isPlaying = false
                        emptyStallMs = 0L
                    }
                }
            }
        } catch (t: Throwable) {
            if (t !is CancellationException) {
                SafeLog.w(TAG, "Playback loop stopped: ${t.message}")
            }
        } finally {
            audioTrackRef = null
            writtenFrames.set(0L)
            playbackStartedElapsedMs.set(0L)
            runCatching {
                track.pause()
                track.flush()
                track.stop()
                track.release()
            }
        }
    }

    private fun writeAudioChunk(track: AudioTrack, chunk: ByteArray) {
        try {
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                track.play()
                playbackStartedElapsedMs.set(SystemClock.elapsedRealtime())
            }
            val writtenBytes = track.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
            if (writtenBytes > 0) {
                writtenFrames.addAndGet((writtenBytes / 2).toLong())
            }
        } finally {
            pendingAudioChunks.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
        }
    }

    private fun pauseAndFlushTrack(track: AudioTrack) {
        runCatching {
            track.pause()
            track.flush()
        }
        writtenFrames.set(0L)
        playbackStartedElapsedMs.set(0L)
    }

    private suspend fun interruptPlaybackInternal(notifyProvider: Boolean) {
        if (notifyProvider) {
            ignoreCurrentTurnAudio.set(true)
        }
        while (playbackQueue.tryReceive().isSuccess) {
            // Drain pending playback audio frames immediately
        }
        pendingAudioChunks.set(0)
        audioTrackRef?.let { track ->
            pauseAndFlushTrack(track)
        }
        ttsBuffer.clear()
        ttsSpeechEngine.stop()
        if (notifyProvider) {
            coordinator.interrupt()
        }
    }

    private fun handleTextProviderTtsChunk(
        delta: String,
        isFinal: Boolean,
        settings: FridaySettings
    ) {
        if (!isFinal && delta.isNotEmpty()) {
            ttsBuffer.append(delta)
            val textSoFar = ttsBuffer.toString()
            val boundary = textSoFar.lastIndexOfAny(charArrayOf('.', '!', '?', '\n'))
            if (boundary >= 18) {
                val sentence = textSoFar.substring(0, boundary + 1).trim()
                ttsBuffer.delete(0, boundary + 1)
                if (sentence.isNotEmpty()) {
                    _uiState.update { it.copy(voiceState = VoiceState.SPEAKING, statusNote = "Speaking...") }
                    scope.launch {
                        ttsSpeechEngine.speak(
                            text = sentence,
                            localeBcp47 = settings.language.bcp47,
                            speechRate = settings.speechRate,
                            flushQueue = false
                        )
                    }
                }
            }
        } else if (isFinal) {
            val remaining = ttsBuffer.toString().trim()
            ttsBuffer.clear()
            val toSpeak = remaining.ifEmpty {
                // If provider returned a single non-streaming block
                if (delta.isNotBlank() && !_uiState.value.messages.lastOrNull()?.text.isNullOrBlank()) {
                    ""
                } else delta.trim()
            }
            if (toSpeak.isNotEmpty()) {
                _uiState.update { it.copy(voiceState = VoiceState.SPEAKING, statusNote = "Speaking...") }
                scope.launch {
                    ttsSpeechEngine.speak(
                        text = toSpeak,
                        localeBcp47 = settings.language.bcp47,
                        speechRate = settings.speechRate,
                        flushQueue = false
                    )
                }
            }
        }
    }

    private fun flushRemainingTts(settings: FridaySettings) {
        val remaining = ttsBuffer.toString().trim()
        ttsBuffer.clear()
        if (remaining.isNotEmpty()) {
            scope.launch {
                ttsSpeechEngine.speak(
                    text = remaining,
                    localeBcp47 = settings.language.bcp47,
                    speechRate = settings.speechRate,
                    flushQueue = false
                )
            }
        }
    }

    private fun finalizeStreamingAssistantMessage() {
        _uiState.update { state ->
            val current = state.messages.toMutableList()
            val lastIdx = current.indexOfLast { !it.isUser && it.isStreaming }
            if (lastIdx >= 0) {
                current[lastIdx] = current[lastIdx].copy(
                    text = current[lastIdx].text.trim(),
                    isStreaming = false
                )
                state.copy(messages = current)
            } else {
                state
            }
        }
    }

    private fun appendOrUpdateTranscript(
        isUser: Boolean,
        delta: String,
        isFinal: Boolean,
        replaceStreaming: Boolean
    ) {
        val cleanDelta = delta
        if (cleanDelta.isEmpty() && !isFinal) return
        _uiState.update { state ->
            val current = state.messages.toMutableList()
            val last = current.lastOrNull()
            if (last != null && last.isUser == isUser && last.isStreaming) {
                val nextText = when {
                    replaceStreaming && cleanDelta.isNotBlank() -> cleanDelta.trim()
                    cleanDelta.isNotEmpty() -> (last.text + cleanDelta)
                    else -> last.text
                }
                current[current.lastIndex] = last.copy(
                    text = nextText,
                    isStreaming = !isFinal
                )
            } else if (cleanDelta.isNotBlank()) {
                current += ConversationMessage(
                    isUser = isUser,
                    text = if (isFinal) cleanDelta.trim() else cleanDelta,
                    isStreaming = !isFinal
                )
            }
            if (current.size > 60) {
                current.subList(0, current.size - 60).clear()
            }
            state.copy(messages = current)
        }
    }

    private fun recordFirstResponseLatencyIfNeeded() {
        val start = endOfSpeechElapsedMs.get()
        if (start <= 0L) return
        if (firstResponseRecorded.compareAndSet(false, true)) {
            val latencyMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            latencyTracker.record(LatencyStage.END_OF_SPEECH_TO_FIRST_CLOUD_AUDIO, latencyMs)
            _uiState.update { it.copy(lastFirstAudioLatencyMs = latencyMs) }
            scope.launch {
                auditLogger.log(
                    AuditEvent(
                        category = "VOICE",
                        action = "CLOUD_TURN_LATENCY",
                        summary = "First response in ${latencyMs} ms (${_uiState.value.activeProviderName ?: "provider"})",
                        riskLevel = RiskLevel.LOW,
                        outcome = "SUCCESS"
                    )
                )
            }
        }
    }

    private fun routePreferredCommunicationDevice(audioManager: AudioManager) {
        val devices = audioManager.availableCommunicationDevices
        val preferred = devices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        } ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        preferred?.let { audioManager.setCommunicationDevice(it) }
    }

    private fun buildSystemPrompt(settings: FridaySettings): String = buildString {
        append("You are ${settings.assistantName}, a private personal voice assistant on Android. ")
        if (settings.personalityPrompt.isNotBlank()) {
            append(settings.personalityPrompt.trim())
        }
        append(" Keep spoken answers concise and natural.")
    }

    private fun scheduleIdleDisconnect() {
        idleDisconnectJob?.cancel()
        idleDisconnectJob = scope.launch {
            delay(IDLE_DISCONNECT_MS)
            if (_uiState.value.isSessionActive &&
                !_uiState.value.isPushToTalkActive &&
                _uiState.value.voiceState == VoiceState.IDLE
            ) {
                SafeLog.i(TAG, "Auto-disconnecting idle provider session after ${IDLE_DISCONNECT_MS / 1000}s")
                sessionMutex.withLock {
                    endSessionLocked("Disconnected after 90s idle")
                }
            }
        }
    }

    private fun cancelIdleTimer() {
        idleDisconnectJob?.cancel()
        idleDisconnectJob = null
    }

    private suspend fun endSessionLocked(note: String) {
        cancelIdleTimer()
        isPttStreaming.set(false)
        runCatching { liveAsrSession.cancel() }
        ttsSpeechEngine.stop()
        runCatching { coordinator.disconnect() }
        sessionJob?.cancelAndJoin()
        sessionJob = null
        connectedSignal = null
        _uiState.update {
            it.copy(
                isSessionActive = false,
                isPushToTalkActive = false,
                voiceState = VoiceState.IDLE,
                activeProviderName = null,
                activeProviderModel = null,
                activeProviderType = null,
                inputLevelDbfs = -90f,
                aecActive = false,
                statusNote = note
            )
        }
    }

    companion object {
        private const val TAG = "VoiceController"
        private const val CAPTURE_SAMPLE_RATE_HZ = 16_000
        private const val OUTPUT_SAMPLE_RATE_HZ = 16_000
        private const val VAD_WINDOW_SIZE = 512
        private const val BARGE_IN_VAD_THRESHOLD = 0.70f
        private const val BARGE_IN_MIN_RMS_DBFS = -38.0f
        private const val BARGE_IN_CONSECUTIVE_FRAMES = 3
        private const val AEC_CONVERGENCE_MS = 450L
        private const val IDLE_DISCONNECT_MS = 90_000L
    }
}
