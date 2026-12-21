package com.friday.assistant.voice

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import com.friday.assistant.core.audio.AudioSessionManager
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.memory.MemoryStore
import com.friday.assistant.core.memory.NoOpMemoryStore
import com.friday.assistant.core.metrics.LatencyStage
import com.friday.assistant.core.metrics.LatencyTracker
import com.friday.assistant.core.orchestration.AgentTask
import com.friday.assistant.core.orchestration.TaskStatus
import com.friday.assistant.core.orchestration.TaskStep
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.AuthorizationBinding
import com.friday.assistant.core.safety.ConfirmationDecision
import com.friday.assistant.core.safety.ConfirmationPolicy
import com.friday.assistant.core.safety.ConfirmationRequest
import com.friday.assistant.core.safety.ConfirmationSource
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.providers.FailoverProviderCoordinator
import com.friday.assistant.providers.ModelRouter
import com.friday.assistant.providers.PcmResampler
import com.friday.assistant.providers.ProviderEvent
import com.friday.assistant.providers.RouteSelectionDecision
import com.friday.assistant.settings.FridaySettings
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.ProviderType
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolCandidate
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolRegistry
import com.friday.assistant.tools.router.ImmediateControlAction
import com.friday.assistant.tools.router.IntentLayer
import com.friday.assistant.tools.router.IntentRouteDecision
import com.friday.assistant.tools.router.IntentStepSpec
import com.friday.assistant.wake.SherpaSileroVad
import com.friday.assistant.wake.WakeWordEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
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

data class PendingCandidateUi(
    val id: String,
    val displayTitle: String,
    val subtitle: String,
    val patchedArgs: JsonObject
)

data class PendingConfirmationUi(
    val id: String,
    val toolName: String,
    val actionCategory: ActionCategory,
    val riskLevel: RiskLevel,
    val summary: String,
    val readBackText: String,
    val readBackCompleted: Boolean,
    val awaitingVoice: Boolean,
    val candidates: List<PendingCandidateUi> = emptyList()
)

data class ConversationUiState(
    val voiceState: VoiceState = VoiceState.IDLE,
    val isSessionActive: Boolean = false,
    val isConversationActive: Boolean = false,
    val isPushToTalkActive: Boolean = false,
    val activeProviderName: String? = null,
    val activeProviderModel: String? = null,
    val activeProviderType: ProviderType? = null,
    val failoverBanner: String? = null,
    val errorBanner: String? = null,
    val statusNote: String? = null,
    val lastPathLabel: String? = null,
    val pendingConfirmation: PendingConfirmationUi? = null,
    val messages: List<ConversationMessage> = emptyList(),
    val inputLevelDbfs: Float = -90f,
    val noiseFloorDbfs: Float = -90f,
    val snrDb: Float = 0f,
    val isClientSilenced: Boolean = false,
    val activeAudioDevice: String? = null,
    val lastFirstAudioLatencyMs: Long? = null,
    val lastWakeToListeningMs: Long? = null,
    val aecActive: Boolean = false
)

/** High-frequency audio level telemetry decoupled from [ConversationUiState] (D-19). */
data class AudioTelemetryUi(
    val inputLevelDbfs: Float = -90f,
    val noiseFloorDbfs: Float = -90f,
    val snrDb: Float = 0f
)

/**
 * Coordinates Friday's voice conversation engine across modular collaborators:
 * - [VoiceStateMachine]: authoritative 10-stage state machine & session/turn token fencing
 * - [WakeCoordinator]: wake stop + 300–750 ms pre-roll continuity handover
 * - [SpeechInputEngine]: ASR + full-duplex VOICE_COMMUNICATION capture, AEC, VAD barge-in & endpointing
 * - [SpeechOutputEngine]: 16 kHz AudioTrack PCM streaming + incremental clause TTS & immediate flush
 * - [SessionCoordinator]: warm provider lifecycle, 90s idle teardown, BT/telephony routing & prompts
 * - [ConversationContextTracker]: multi-turn reference resolution, corrections & adaptive windowing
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
    private val toolRegistry: ToolRegistry,
    private val latencyTracker: LatencyTracker,
    private val auditLogger: AuditLogger,
    private val wakeWordEngine: WakeWordEngine,
    private val memoryStore: MemoryStore,
    private val audioSessionManager: AudioSessionManager,
    private val conversationOrchestrator: ConversationOrchestrator,
    private val automationVoiceGateway: com.friday.assistant.core.automation.AutomationVoiceGateway =
        com.friday.assistant.core.automation.AutomationVoiceGateway()
) {
    constructor(
        context: Context,
        coordinator: FailoverProviderCoordinator,
        settingsRepository: SettingsRepository,
        providerRepository: ProviderRepository,
        sileroVad: SherpaSileroVad,
        liveAsrSession: LiveAsrSession,
        ttsSpeechEngine: TtsSpeechEngine,
        toolRegistry: ToolRegistry,
        latencyTracker: LatencyTracker,
        auditLogger: AuditLogger,
        wakeWordEngine: WakeWordEngine,
        memoryStore: MemoryStore,
        audioSessionManager: AudioSessionManager
    ) : this(
        context = context,
        coordinator = coordinator,
        settingsRepository = settingsRepository,
        providerRepository = providerRepository,
        sileroVad = sileroVad,
        liveAsrSession = liveAsrSession,
        ttsSpeechEngine = ttsSpeechEngine,
        toolRegistry = toolRegistry,
        latencyTracker = latencyTracker,
        auditLogger = auditLogger,
        wakeWordEngine = wakeWordEngine,
        memoryStore = memoryStore,
        audioSessionManager = audioSessionManager,
        conversationOrchestrator = ConversationOrchestrator.createDefaultForLegacyWiring(
            toolRegistry = toolRegistry,
            modelRouter = ModelRouter(providerRepository),
            auditLogger = auditLogger
        )
    )

    constructor(
        context: Context,
        coordinator: FailoverProviderCoordinator,
        settingsRepository: SettingsRepository,
        providerRepository: ProviderRepository,
        sileroVad: SherpaSileroVad,
        liveAsrSession: LiveAsrSession,
        ttsSpeechEngine: TtsSpeechEngine,
        toolRegistry: ToolRegistry,
        latencyTracker: LatencyTracker,
        auditLogger: AuditLogger,
        wakeWordEngine: WakeWordEngine,
        memoryStore: MemoryStore
    ) : this(
        context = context,
        coordinator = coordinator,
        settingsRepository = settingsRepository,
        providerRepository = providerRepository,
        sileroVad = sileroVad,
        liveAsrSession = liveAsrSession,
        ttsSpeechEngine = ttsSpeechEngine,
        toolRegistry = toolRegistry,
        latencyTracker = latencyTracker,
        auditLogger = auditLogger,
        wakeWordEngine = wakeWordEngine,
        memoryStore = memoryStore,
        audioSessionManager = AudioSessionManager()
    )

    constructor(
        context: Context,
        coordinator: FailoverProviderCoordinator,
        settingsRepository: SettingsRepository,
        providerRepository: ProviderRepository,
        sileroVad: SherpaSileroVad,
        liveAsrSession: LiveAsrSession,
        ttsSpeechEngine: TtsSpeechEngine,
        toolRegistry: ToolRegistry,
        latencyTracker: LatencyTracker,
        auditLogger: AuditLogger,
        wakeWordEngine: WakeWordEngine
    ) : this(
        context = context,
        coordinator = coordinator,
        settingsRepository = settingsRepository,
        providerRepository = providerRepository,
        sileroVad = sileroVad,
        liveAsrSession = liveAsrSession,
        ttsSpeechEngine = ttsSpeechEngine,
        toolRegistry = toolRegistry,
        latencyTracker = latencyTracker,
        auditLogger = auditLogger,
        wakeWordEngine = wakeWordEngine,
        memoryStore = NoOpMemoryStore,
        audioSessionManager = AudioSessionManager()
    )

    private sealed interface GateDecision {
        data class CandidateSelected(val candidate: PendingCandidateUi) : GateDecision
        data class Confirmed(val source: ConfirmationSource, val spokenPhrase: String? = null) : GateDecision
        data class Rejected(val reason: String) : GateDecision
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val toolGateMutex = Mutex()
    private val historySessionId = UUID.randomUUID().toString()

    private val stateMachine = VoiceStateMachine(VoiceStage.STANDBY)
    private val contextTracker = ConversationContextTracker()
    private val audioRoutingMonitor = AudioRoutingMonitor(context)
    private val wakeCoordinator = WakeCoordinator(wakeWordEngine, stateMachine)
    private val speechOutputEngine = SpeechOutputEngine(ttsSpeechEngine, stateMachine)
    private val speechInputEngine = SpeechInputEngine(
        context = context,
        liveAsrSession = liveAsrSession,
        sileroVad = sileroVad,
        audioSessionManager = audioSessionManager,
        audioRoutingMonitor = audioRoutingMonitor,
        stateMachine = stateMachine
    )
    private val sessionCoordinator = SessionCoordinator(
        context = context,
        coordinator = coordinator,
        settingsRepository = settingsRepositoryCompat(),
        providerRepository = providerRepository,
        toolRegistry = toolRegistry,
        memoryStore = memoryStore,
        stateMachine = stateMachine,
        contextTracker = contextTracker,
        audioRoutingMonitor = audioRoutingMonitor,
        speechInputEngine = speechInputEngine,
        speechOutputEngine = speechOutputEngine
    )
    private val multilingualAsrRouter by lazy {
        MultilingualAsrRouter(
            asrProbe = OnDeviceAsrProbe(context, wakeWordEngine),
            sherpaStreamingAsrEngine = SherpaStreamingAsrEngine(context)
        )
    }

    private val _uiState = MutableStateFlow(ConversationUiState())
    val uiState: StateFlow<ConversationUiState> = _uiState.asStateFlow()
    private val _audioTelemetry = MutableStateFlow(AudioTelemetryUi())
    val audioTelemetry: StateFlow<AudioTelemetryUi> = _audioTelemetry.asStateFlow()
    private val _wakeReconcileEvents = MutableSharedFlow<String>(extraBufferCapacity = 32)
    /**
     * Emits a reason whenever a conversation/turn stops, times out, fails, or releases audio
     * resources so FridayAssistantService unconditionally reconciles back to WAKE_STANDBY
     * without relying on UI state diffs (prevents distinctUntilChanged deadlocks).
     */
    val wakeReconcileEvents: SharedFlow<String> = _wakeReconcileEvents.asSharedFlow()
    val engineSnapshot: StateFlow<VoiceEngineSnapshot> = stateMachine.snapshot
    val activeTask: StateFlow<AgentTask?> = conversationOrchestrator.activeTask
    val lastRouteDecision: StateFlow<IntentRouteDecision?> = conversationOrchestrator.lastRouteDecision

    private var asrJob: Job? = null
    private val conversationActive = AtomicBoolean(false)
    private var conversationListenJob: Job? = null
    private var conversationWindowStartedAtMs = AtomicLong(0L)
    private var lastUiRmsPublishMs = 0L

    @Volatile
    private var activeGateDeferred: CompletableDeferred<GateDecision>? = null

    private val isPttStreaming = AtomicBoolean(false)
    private val pttUsingAsr = AtomicBoolean(false)
    private val pttPromotedToTap = AtomicBoolean(false)
    private val pttPressedAtElapsedMs = AtomicLong(0L)
    private val fromWakeHandoverFlag = AtomicBoolean(false)
    private val asrTurnSeq = AtomicLong(0L)
    private val endOfSpeechElapsedMs = AtomicLong(0L)
    private val firstResponseRecorded = AtomicBoolean(false)

    init {
        audioRoutingMonitor.start()
        observeAudioRouteEvents()
        scope.launch {
            var previous: Boolean? = null
            settingsRepository.settings.collect { settings ->
                // Clear active sessions/transcripts when transitioning INTO private mode (D-17),
                // without spuriously calling emergencyStopAll() on cold startup when idle.
                if (previous == false && settings.privateMode) {
                    conversationOrchestrator.emergencyStopAll("Privacy mode enabled")
                    endSession()
                    conversationOrchestrator.clearPrivateContext()
                    clearTranscript()
                } else if (previous == true && !settings.privateMode) {
                    conversationOrchestrator.clearPrivateContext()
                }
                previous = settings.privateMode
            }
        }
    }

    private fun settingsRepositoryCompat() = object : SessionCoordinator.SettingsRepositoryCompat {
        override suspend fun currentSettings(): FridaySettings = settingsRepository.settings.first()
    }

    private fun observeAudioRouteEvents() {
        scope.launch {
            audioRoutingMonitor.events.collect { event ->
                when (event) {
                    is AudioRouteEvent.TelephonyPreempted -> {
                        SafeLog.w(TAG, "Telephony call preempted assistant audio (mode=${event.mode})")
                        stopConversationListening()
                        stateMachine.updateCaptureState(AudioCaptureState.SUSPENDED_TELEPHONY)
                        if (_uiState.value.isSessionActive || _uiState.value.isPushToTalkActive) {
                            stateMachine.transition(VoiceStage.RECOVERING, reason = "Telephony call active")
                            interrupt()
                            endSession()
                            _uiState.update {
                                it.copy(statusNote = "Paused for phone call")
                            }
                        }
                    }
                    is AudioRouteEvent.TelephonyEnded -> {
                        stateMachine.updateCaptureState(AudioCaptureState.IDLE)
                        stateMachine.transition(VoiceStage.STANDBY, reason = "Telephony call ended")
                        _uiState.update { state ->
                            if (state.statusNote?.contains("phone call", ignoreCase = true) == true) {
                                state.copy(statusNote = "Phone call ended; ready")
                            } else {
                                state
                            }
                        }
                        emitWakeReconcile("TELEPHONY_ENDED")
                    }
                    is AudioRouteEvent.HeadsetChanged -> {
                        if (_uiState.value.isSessionActive &&
                            _uiState.value.activeProviderType?.isRestTextProvider != true
                        ) {
                            val dev = audioRoutingMonitor.routePreferredCommunicationDevice()
                            val label = dev?.let { "${it.productName} (type=${it.type})" } ?: event.deviceLabel
                            _uiState.update {
                                it.copy(
                                    activeAudioDevice = label,
                                    statusNote = if (event.connected) {
                                        "Audio routed to ${label ?: "headset"}"
                                    } else {
                                        "Headset disconnected; using speaker"
                                    }
                                )
                            }
                        } else {
                            // Re-evaluate wake capture route after Bluetooth/headset hot-swap.
                            emitWakeReconcile("HEADSET_CHANGED:${event.connected}")
                        }
                    }
                }
            }
        }
    }

    fun isWakeStandbyReady(): Boolean {
        val state = _uiState.value
        val holdsLiveSessionMic = state.isSessionActive && state.activeProviderType?.isRestTextProvider != true
        return !conversationActive.get() &&
            state.voiceState == VoiceState.IDLE &&
            !state.isPushToTalkActive &&
            state.pendingConfirmation == null &&
            !holdsLiveSessionMic
    }

    private fun emitWakeReconcile(reason: String) {
        SafeLog.d(TAG, "[LIFECYCLE] wakeReconcile($reason) ready=${isWakeStandbyReady()}")
        _wakeReconcileEvents.tryEmit(reason)
    }

    fun hasRecordAudioPermission(): Boolean = speechInputEngine.hasRecordAudioPermission()

    suspend fun evaluateAsrLanguages(): List<LanguageAsrCapabilityReport> {
        val hasStreamingProvider = providerRepository.providerConfigs.first().any {
            it.enabled && !it.type.isRestTextProvider
        }
        return multilingualAsrRouter.evaluateAllLanguages(hasStreamingProvider)
    }

    private fun transitionStage(
        target: VoiceStage,
        expectedSessionId: Long? = null,
        expectedTurnId: Long? = null,
        reason: String = ""
    ) {
        stateMachine.transition(
            target = target,
            expectedSessionId = expectedSessionId,
            expectedTurnId = expectedTurnId,
            reason = reason
        )
    }

    private fun keepConversationListening() {
        if (!conversationActive.compareAndSet(false, true)) return
        conversationWindowStartedAtMs.set(SystemClock.elapsedRealtime())
        _uiState.update { it.copy(isConversationActive = true) }
        conversationListenJob = scope.launch {
            while (isActive && conversationActive.get()) {
                delay(350L)
                val settings = runCatching { settingsRepository.settings.first() }.getOrNull()
                if (settings != null && !settings.persistentConversationEnabled) {
                    stopConversationListening()
                    break
                }
                val state = _uiState.value
                val windowMs = contextTracker.computeAdaptiveWindowMs(
                    baseWindowMs = settings?.conversationWindowMs ?: 12_000L,
                    hasPendingChoicesOrConfirmation = state.pendingConfirmation != null,
                    multiStepActive = stateMachine.current.activeBackgroundTasks.isNotEmpty()
                )
                val idleElapsed = SystemClock.elapsedRealtime() - conversationWindowStartedAtMs.get()
                if (state.voiceState == VoiceState.IDLE && !state.isPushToTalkActive &&
                    state.pendingConfirmation == null && asrJob?.isActive != true &&
                    !speechOutputEngine.isTtsSpeaking && idleElapsed > windowMs
                ) {
                    stopConversationListening("CONVERSATION_TIMEOUT")
                    _uiState.update { it.copy(statusNote = "Conversation paused after inactivity") }
                    break
                }
                if (state.voiceState == VoiceState.IDLE && !state.isPushToTalkActive &&
                    state.pendingConfirmation == null && asrJob?.isActive != true &&
                    !speechOutputEngine.isTtsSpeaking
                ) {
                    if (!hasRecordAudioPermission()) {
                        stopConversationListening()
                        break
                    }
                    val audioMode = audioRoutingMonitor.snapshot.value.audioMode
                    if (AudioRoutingMonitor.isTelephonyMode(audioMode)) continue
                    pttUsingAsr.set(true)
                    pttPromotedToTap.set(true)
                    speechOutputEngine.resetTurnAudioSuppression()
                    sessionCoordinator.cancelIdleTimer()
                    startAsrTurn(triggerSource = "CONVERSATION")
                } else if (state.voiceState != VoiceState.IDLE) {
                    conversationWindowStartedAtMs.set(SystemClock.elapsedRealtime())
                }
            }
        }
    }

    private fun stopConversationListening(reason: String = "CONVERSATION_STOPPED") {
        val wasActive = conversationActive.getAndSet(false)
        conversationListenJob?.cancel()
        conversationListenJob = null
        _uiState.update { it.copy(isConversationActive = false) }
        if (wasActive) {
            emitWakeReconcile(reason)
        }
    }

    suspend fun startPushToTalk(asTapToTalk: Boolean = false) {
        if (!hasRecordAudioPermission()) {
            _uiState.update {
                it.copy(errorBanner = "Microphone permission is required for Push-to-Talk.")
            }
            return
        }
        val audioMode = context.getSystemService(AudioManager::class.java).mode
        if (AudioRoutingMonitor.isTelephonyMode(audioMode)) {
            _uiState.update {
                it.copy(errorBanner = "Telephony call active; Friday will not interfere with call audio.")
            }
            return
        }

        if (_uiState.value.voiceState == VoiceState.SPEAKING) {
            interruptPlaybackInternal(notifyProvider = true)
        }
        speechOutputEngine.resetTurnAudioSuppression()
        sessionCoordinator.cancelIdleTimer()
        fromWakeHandoverFlag.set(false)

        val useOnDeviceAsrFirst = !_uiState.value.isSessionActive ||
            _uiState.value.activeProviderType?.isRestTextProvider == true
        if (useOnDeviceAsrFirst) {
            pttUsingAsr.set(true)
            pttPromotedToTap.set(asTapToTalk)
            pttPressedAtElapsedMs.set(if (asTapToTalk) 0L else SystemClock.elapsedRealtime())
            transitionStage(VoiceStage.LISTENING, reason = "Push-to-talk started")
            _uiState.update {
                it.copy(
                    voiceState = VoiceState.LISTENING,
                    isPushToTalkActive = true,
                    errorBanner = null,
                    statusNote = if (asTapToTalk) {
                        "Listening (tap Done when finished)..."
                    } else {
                        "Preparing mic..."
                    }
                )
            }
            val preRoll = wakeCoordinator.stopAndDrainPreRoll()
            startAsrTurn(preRollPcm16 = preRoll, stripWakePrefix = false)
        } else {
            pttUsingAsr.set(false)
            pttPromotedToTap.set(false)
            pttPressedAtElapsedMs.set(SystemClock.elapsedRealtime())
            isPttStreaming.set(true)
            transitionStage(VoiceStage.LISTENING, reason = "Live audio PTT started")
            _uiState.update {
                it.copy(
                    voiceState = VoiceState.LISTENING,
                    isPushToTalkActive = true,
                    errorBanner = null,
                    lastPathLabel = "Cloud Path (Live)",
                    statusNote = "Listening (live audio)..."
                )
            }
            val preRoll = wakeCoordinator.stopAndDrainPreRoll()
            if (preRoll.isNotEmpty()) {
                val bytes = PcmResampler.shortsToBytes(preRoll, preRoll.size)
                coordinator.sendUserAudio(bytes, 16_000)
            }
        }
        if (asTapToTalk) keepConversationListening()
    }

    suspend fun startConversationFromWakeText(text: String) {
        if (text.isBlank()) {
            startWakeTriggeredTurn(triggerSource = "ATOMIC_WAKE")
        } else {
            transitionStage(VoiceStage.UNDERSTANDING, reason = "Wake text command")
            _uiState.update { it.copy(voiceState = VoiceState.THINKING, isPushToTalkActive = false) }
            keepConversationListening()
            sendTextPrompt(text)
        }
    }

    suspend fun startWakeTriggeredTurn(
        detectedAtElapsedMs: Long = SystemClock.elapsedRealtime(),
        triggerSource: String = "WAKE_WORD"
    ) {
        if (!hasRecordAudioPermission()) {
            _uiState.update {
                it.copy(errorBanner = "Microphone permission is required for voice activation.")
            }
            return
        }
        val audioMode = context.getSystemService(AudioManager::class.java).mode
        if (AudioRoutingMonitor.isTelephonyMode(audioMode)) {
            SafeLog.w(TAG, "Ignoring $triggerSource trigger during active telephony call")
            return
        }

        if (_uiState.value.voiceState == VoiceState.SPEAKING) {
            interruptPlaybackInternal(notifyProvider = true)
        }
        speechOutputEngine.resetTurnAudioSuppression()
        sessionCoordinator.cancelIdleTimer()
        fromWakeHandoverFlag.set(true)
        pttUsingAsr.set(true)
        pttPromotedToTap.set(true)
        pttPressedAtElapsedMs.set(0L)
        transitionStage(VoiceStage.ACTIVATING, reason = "Wake handover ($triggerSource)")
        _uiState.update {
            it.copy(
                voiceState = VoiceState.LISTENING,
                isPushToTalkActive = true,
                lastWakeToListeningMs = null,
                errorBanner = null,
                statusNote = "Preparing mic..."
            )
        }
        val preRoll = wakeCoordinator.stopAndDrainPreRoll(WakeCoordinator.DEFAULT_PREROLL_SAMPLES)
        startAsrTurn(
            wakeDetectedAtElapsedMs = detectedAtElapsedMs,
            triggerSource = triggerSource,
            preRollPcm16 = preRoll,
            stripWakePrefix = true
        )
        val settings = runCatching { settingsRepository.settings.first() }.getOrNull()
        if (settings?.persistentConversationEnabled != false) {
            keepConversationListening()
        }
    }

    suspend fun stopPushToTalk(explicitTapDone: Boolean = false) {
        if (explicitTapDone && conversationActive.get()) {
            interrupt()
            return
        }
        val state = _uiState.value
        val usedAsr = pttUsingAsr.get()
        val heldDurationMs = if (pttPromotedToTap.get()) {
            QUICK_TAP_PROMOTE_MS
        } else {
            val pressedAt = pttPressedAtElapsedMs.get()
            if (pressedAt > 0L) (SystemClock.elapsedRealtime() - pressedAt).coerceAtLeast(0L) else QUICK_TAP_PROMOTE_MS
        }
        val action = decidePttReleaseAction(
            isPushToTalkActive = state.isPushToTalkActive,
            usedAsr = usedAsr,
            heldDurationMs = heldDurationMs,
            hasHeardSpeech = speechInputEngine.hasHeardAsrSpeech(),
            explicitTapDone = explicitTapDone
        )

        when (action) {
            PttReleaseAction.IGNORE_NOT_ACTIVE -> return
            PttReleaseAction.PROMOTE_TO_TAP_TO_TALK -> {
                pttPromotedToTap.set(true)
                _uiState.update {
                    it.copy(statusNote = "Listening (tap Done when finished)...")
                }
                return
            }
            PttReleaseAction.FINISH_ASR_TURN -> {
                isPttStreaming.set(false)
                pttPromotedToTap.set(false)
                endOfSpeechElapsedMs.set(SystemClock.elapsedRealtime())
                firstResponseRecorded.set(false)
                transitionStage(VoiceStage.UNDERSTANDING, reason = "Finalizing speech")
                _uiState.update {
                    it.copy(
                        isPushToTalkActive = false,
                        voiceState = VoiceState.THINKING,
                        statusNote = "Finalizing speech..."
                    )
                }
                speechInputEngine.finishAsrListening()
            }
            PttReleaseAction.FINISH_LIVE_AUDIO_TURN -> {
                isPttStreaming.set(false)
                pttPromotedToTap.set(false)
                endOfSpeechElapsedMs.set(SystemClock.elapsedRealtime())
                firstResponseRecorded.set(false)
                transitionStage(VoiceStage.UNDERSTANDING, reason = "Finished live audio turn")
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
    }

    suspend fun sendTextPrompt(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        processFinalUserUtterance(clean, fromVoice = false, triggerSource = "TEXT")
    }

    private suspend fun processFinalUserUtterance(
        rawUtterance: String,
        fromVoice: Boolean,
        triggerSource: String,
        asrUsedOnDevice: Boolean? = null
    ) {
        val clean = rawUtterance.trim()
        if (clean.isEmpty()) return

        val immediateCheck = conversationOrchestrator.classifyIntent(clean)
        if (immediateCheck is IntentRouteDecision.ImmediateControl) {
            when (immediateCheck.action) {
                ImmediateControlAction.EMERGENCY_STOP -> {
                    appendOrUpdateTranscript(
                        isUser = true,
                        delta = clean,
                        isFinal = true,
                        replaceStreaming = fromVoice
                    )
                    conversationOrchestrator.emergencyStopAll("Voice emergency stop ($triggerSource)")
                    interrupt()
                    if (!fromVoice) {
                        appendOrUpdateTranscript(
                            isUser = false,
                            delta = "Emergency stop activated. Pending actions cleared.",
                            isFinal = true,
                            replaceStreaming = false
                        )
                    }
                    _uiState.update { it.copy(statusNote = "Emergency stop activated") }
                    return
                }
                ImmediateControlAction.STOP_ALL -> {
                    appendOrUpdateTranscript(
                        isUser = true,
                        delta = clean,
                        isFinal = true,
                        replaceStreaming = fromVoice
                    )
                    interrupt()
                    auditLogger.log(
                        AuditEvent(
                            category = "VOICE",
                            action = "SPOKEN_STOP",
                            summary = "Stopped active turn via stop command ($triggerSource)",
                            riskLevel = RiskLevel.LOW,
                            outcome = "SUCCESS"
                        )
                    )
                    if (!fromVoice) {
                        appendOrUpdateTranscript(isUser = false, delta = "Stopped.", isFinal = true, replaceStreaming = false)
                    }
                    _uiState.update {
                        it.copy(statusNote = if (fromVoice) "Stopped by voice" else "Stopped by command")
                    }
                    return
                }
                ImmediateControlAction.MUTE_AUDIO,
                ImmediateControlAction.UNMUTE_AUDIO,
                ImmediateControlAction.PAUSE_MEDIA,
                ImmediateControlAction.RESUME_MEDIA -> Unit // Handled below as local deterministic plan
            }
        }

        if (_uiState.value.voiceState == VoiceState.SPEAKING) {
            interruptPlaybackInternal(notifyProvider = true)
        }

        sessionCoordinator.cancelIdleTimer()
        speechOutputEngine.resetTurnAudioSuppression()
        appendOrUpdateTranscript(
            isUser = true,
            delta = clean,
            isFinal = true,
            replaceStreaming = fromVoice
        )
        val automationSettings = settingsRepository.settings.first()
        if (!automationSettings.privateMode && !automationSettings.automationsSuspended && automationVoiceGateway.dispatch(clean)) {
            val notice = "Your routine is queued. Open Automations to check its status."
            appendOrUpdateTranscript(isUser = false, delta = notice, isFinal = true, replaceStreaming = false)
            transitionStage(VoiceStage.STANDBY, reason = "Automation phrase matched")
            _uiState.update { it.copy(voiceState = VoiceState.IDLE, statusNote = "Routine queued") }
            return
        }
        endOfSpeechElapsedMs.set(SystemClock.elapsedRealtime())
        firstResponseRecorded.set(false)

        val resolvedPrompt = when (val followUp = contextTracker.resolveFollowUp(clean)) {
            is ConversationContextTracker.FollowUpResolution.CancelActiveAndSwitch -> {
                activeGateDeferred?.complete(GateDecision.Rejected("Cancelled and switched"))
                speechOutputEngine.flushImmediate(suppressRemainingTurnAudio = true)
                coordinator.interrupt()
                val next = followUp.newPrompt
                if (next.isNullOrBlank()) {
                    transitionStage(VoiceStage.STANDBY, reason = "Cancelled active turn")
                    _uiState.update {
                        it.copy(voiceState = VoiceState.IDLE, statusNote = "Cancelled")
                    }
                    return
                }
                next
            }
            is ConversationContextTracker.FollowUpResolution.NeedsClarification -> {
                transitionStage(VoiceStage.SPEAKING, reason = "Clarifying ambiguous reference")
                appendOrUpdateTranscript(
                    isUser = false,
                    delta = followUp.question,
                    isFinal = true,
                    replaceStreaming = false
                )
                if (fromVoice) {
                    val settings = settingsRepository.settings.first()
                    _uiState.update { it.copy(voiceState = VoiceState.SPEAKING, statusNote = "Asking for clarification...") }
                    speechOutputEngine.speakSingleAndAwait(followUp.question, settings)
                }
                transitionStage(VoiceStage.STANDBY, reason = "Clarification asked")
                _uiState.update { it.copy(voiceState = VoiceState.IDLE, statusNote = "Ready") }
                return
            }
            is ConversationContextTracker.FollowUpResolution.ResolvedUtterance -> {
                followUp.rewrittenPrompt
            }
        }
        contextTracker.recordTurn(isUser = true, text = clean)

        val routeDecision = when (val routed = conversationOrchestrator.classifyIntent(resolvedPrompt)) {
            is IntentRouteDecision.ImmediateControl -> immediateControlToLocalPlan(routed) ?: routed
            else -> routed
        }

        if (routeDecision is IntentRouteDecision.LocalActionPlan) {
            val layerLabel = if (routeDecision.layer == IntentLayer.LAYER_2_LOCAL_DETERMINISTIC) {
                "Fast Path • 0 cloud calls"
            } else {
                "Local Semantic • 0 cloud calls"
            }
            val summaryText = routeDecision.steps.joinToString(" -> ") { it.summary }
            transitionStage(VoiceStage.EXECUTING, reason = "Local plan: $summaryText")
            _uiState.update {
                it.copy(
                    voiceState = VoiceState.THINKING,
                    errorBanner = null,
                    lastPathLabel = layerLabel,
                    statusNote = "Running locally: $summaryText"
                )
            }
            if (fromVoice) {
                executeLocalPlanViaOrchestrator(routeDecision, speakSummary = true)
            } else {
                scope.launch {
                    executeLocalPlanViaOrchestrator(routeDecision, speakSummary = false)
                }
            }
            return
        }

        val settings = settingsRepository.settings.first()
        if (routeDecision is IntentRouteDecision.ComplexReasoning) {
            when (val modelDecision = conversationOrchestrator.selectCloudOrLocalRoute(routeDecision, settings)) {
                is RouteSelectionDecision.Blocked -> {
                    val privacyOrBudgetBlocked = settings.privateMode ||
                        settings.routeBudget.localOnlyPrivacyEnforced ||
                        routeDecision.privacySensitive ||
                        modelDecision.reason.contains("cap", ignoreCase = true) ||
                        modelDecision.reason.contains("circuit", ignoreCase = true)
                    if (privacyOrBudgetBlocked) {
                        auditLogger.log(
                            AuditEvent(
                                category = "PRIVACY_OR_BUDGET",
                                action = modelDecision.route.name,
                                summary = modelDecision.reason,
                                riskLevel = RiskLevel.LOW,
                                outcome = "BLOCKED"
                            )
                        )
                        appendOrUpdateTranscript(
                            isUser = false,
                            delta = modelDecision.reason,
                            isFinal = true,
                            replaceStreaming = false
                        )
                        if (fromVoice) {
                            _uiState.update { it.copy(voiceState = VoiceState.SPEAKING, statusNote = "Local-only notice") }
                            speechOutputEngine.speakSingleAndAwait(modelDecision.reason, settings)
                        }
                        transitionStage(VoiceStage.STANDBY, reason = modelDecision.reason)
                        _uiState.update {
                            it.copy(
                                voiceState = VoiceState.IDLE,
                                errorBanner = modelDecision.reason,
                                lastPathLabel = "Local Policy • Blocked Cloud",
                                statusNote = "Ready"
                            )
                        }
                        return
                    }
                }
                is RouteSelectionDecision.LocalSelected,
                is RouteSelectionDecision.CloudSelected -> Unit
            }
        }

        val ready = ensureActiveSessionConnected()
        if (!ready) return

        transitionStage(VoiceStage.UNDERSTANDING, reason = "Sending turn to provider")
        _uiState.update {
            it.copy(
                voiceState = VoiceState.THINKING,
                errorBanner = null,
                lastPathLabel = "Cloud Path",
                statusNote = when (asrUsedOnDevice) {
                    true -> "On-device ASR -> ${it.activeProviderName ?: "Cloud"}"
                    false -> "System ASR fallback -> ${it.activeProviderName ?: "Cloud"}"
                    null -> "Thinking..."
                }
            )
        }
        coordinator.sendUserText(resolvedPrompt)
    }

    fun selectConfirmationCandidate(candidateId: String) {
        val pending = _uiState.value.pendingConfirmation ?: return
        val candidate = pending.candidates.firstOrNull { it.id == candidateId } ?: return
        activeGateDeferred?.complete(GateDecision.CandidateSelected(candidate))
    }

    fun confirmPendingAction() {
        activeGateDeferred?.complete(GateDecision.Confirmed(ConfirmationSource.ON_SCREEN_BUTTON))
    }

    fun cancelPendingAction() {
        activeGateDeferred?.complete(GateDecision.Rejected("Cancelled by user"))
    }

    suspend fun interrupt() {
        val holdsLiveSessionMic = _uiState.value.isSessionActive &&
            _uiState.value.activeProviderType?.isRestTextProvider != true
        SafeLog.i(
            TAG,
            "[LIFECYCLE] interrupt() / stopConversation (holdsLiveSessionMic=$holdsLiveSessionMic, " +
                "voiceState=${_uiState.value.voiceState}, convActive=${conversationActive.get()})"
        )
        conversationActive.set(false)
        conversationListenJob?.cancel()
        conversationListenJob = null
        asrTurnSeq.incrementAndGet()
        activeGateDeferred?.complete(GateDecision.Rejected("Interrupted"))
        val prevAsr = asrJob
        asrJob = null
        isPttStreaming.set(false)
        pttPromotedToTap.set(false)
        pttPressedAtElapsedMs.set(0L)
        speechInputEngine.cancelAsrTurn()
        if (prevAsr != currentCoroutineContext()[Job]) {
            runCatching { prevAsr?.cancelAndJoin() }
        }
        interruptPlaybackInternal(notifyProvider = true)
        if (holdsLiveSessionMic) {
            // Stopping a conversation must immediately release full-duplex mic capture and
            // communication mode instead of leaving holdsSessionMic=true for up to 90s.
            val note = sessionCoordinator.endSession("Conversation stopped")
            transitionStage(VoiceStage.STANDBY, reason = "Conversation stopped")
            _uiState.update {
                it.copy(
                    isSessionActive = false,
                    isConversationActive = false,
                    isPushToTalkActive = false,
                    voiceState = VoiceState.IDLE,
                    pendingConfirmation = null,
                    activeProviderName = null,
                    activeProviderModel = null,
                    activeProviderType = null,
                    inputLevelDbfs = -90f,
                    isClientSilenced = false,
                    aecActive = false,
                    statusNote = note
                )
            }
        } else {
            transitionStage(VoiceStage.STANDBY, reason = "Interrupted")
            _uiState.update {
                it.copy(
                    isConversationActive = false,
                    voiceState = VoiceState.IDLE,
                    isPushToTalkActive = false,
                    pendingConfirmation = null,
                    inputLevelDbfs = -90f,
                    statusNote = "Interrupted"
                )
            }
            scheduleIdleDisconnectIfNeeded()
        }
        emitWakeReconcile("MANUAL_STOP")
    }

    suspend fun endSession() {
        SafeLog.i(TAG, "[LIFECYCLE] endSession()")
        conversationActive.set(false)
        conversationListenJob?.cancel()
        conversationListenJob = null
        asrTurnSeq.incrementAndGet()
        activeGateDeferred?.complete(GateDecision.Rejected("Session ended"))
        val prevAsr = asrJob
        asrJob = null
        pttPromotedToTap.set(false)
        pttPressedAtElapsedMs.set(0L)
        speechInputEngine.cancelAsrTurn()
        if (prevAsr != currentCoroutineContext()[Job]) {
            runCatching { prevAsr?.cancelAndJoin() }
        }
        val note = sessionCoordinator.endSession("Session ended")
        isPttStreaming.set(false)
        _uiState.update {
            it.copy(
                isSessionActive = false,
                isConversationActive = false,
                isPushToTalkActive = false,
                voiceState = VoiceState.IDLE,
                pendingConfirmation = null,
                activeProviderName = null,
                activeProviderModel = null,
                activeProviderType = null,
                inputLevelDbfs = -90f,
                isClientSilenced = false,
                aecActive = false,
                statusNote = note
            )
        }
        emitWakeReconcile("SESSION_ENDED")
    }

    fun dismissErrorBanner() {
        _uiState.update { it.copy(errorBanner = null) }
    }

    fun dismissFailoverBanner() {
        _uiState.update { it.copy(failoverBanner = null) }
    }

    fun clearTranscript() {
        coordinator.clearConversationHistory()
        contextTracker.clear()
        _uiState.update {
            it.copy(
                messages = emptyList(),
                lastFirstAudioLatencyMs = null,
                lastPathLabel = null
            )
        }
    }

    private suspend fun ensureActiveSessionConnected(): Boolean {
        val hasProviders = providerRepository.providerConfigs.first().any { it.enabled }
        if (!hasProviders) {
            _uiState.update {
                it.copy(
                    voiceState = VoiceState.IDLE,
                    errorBanner = "No enabled AI provider found. Enable or add a provider in Settings."
                )
            }
            emitWakeReconcile("NO_PROVIDER")
            return false
        }

        return sessionCoordinator.ensureConnected(
            scope = scope,
            isAlreadyMarkedActive = { _uiState.value.isSessionActive },
            onNoEnabledProvider = {
                _uiState.update {
                    it.copy(errorBanner = "No enabled AI provider found. Enable or add a provider in Settings.")
                }
            },
            onSessionConnecting = {
                transitionStage(VoiceStage.UNDERSTANDING, reason = "Connecting to AI provider")
                _uiState.update {
                    it.copy(
                        isSessionActive = true,
                        voiceState = VoiceState.THINKING,
                        errorBanner = null,
                        failoverBanner = null,
                        statusNote = "Connecting to AI provider..."
                    )
                }
            },
            onProviderEvent = { event, settings, readySignal ->
                handleProviderEvent(event, settings, readySignal)
            },
            onStartCapture = {
                scope.launch { startFullDuplexCaptureLoop() }
            },
            onPcmDrained = {
                if (_uiState.value.voiceState == VoiceState.SPEAKING &&
                    !_uiState.value.isPushToTalkActive
                ) {
                    transitionStage(VoiceStage.STANDBY, reason = "Audio playback completed")
                    _uiState.update { it.copy(voiceState = VoiceState.IDLE, statusNote = "Ready") }
                    scheduleIdleDisconnectIfNeeded()
                    emitWakeReconcile("PCM_DRAINED")
                }
            },
            onTtsSpeakingStopped = {
                if (_uiState.value.activeProviderType?.isRestTextProvider == true &&
                    _uiState.value.voiceState == VoiceState.SPEAKING &&
                    !_uiState.value.isPushToTalkActive &&
                    speechOutputEngine.isBufferEmpty()
                ) {
                    transitionStage(VoiceStage.STANDBY, reason = "TTS playback completed")
                    _uiState.update { it.copy(voiceState = VoiceState.IDLE, statusNote = "Ready") }
                    scheduleIdleDisconnectIfNeeded()
                    emitWakeReconcile("TTS_COMPLETED")
                }
            },
            onSessionEnded = { err ->
                isPttStreaming.set(false)
                transitionStage(VoiceStage.STANDBY, reason = err ?: "Session closed")
                _uiState.update {
                    it.copy(
                        isSessionActive = false,
                        isPushToTalkActive = false,
                        voiceState = VoiceState.IDLE,
                        activeProviderName = null,
                        activeProviderModel = null,
                        activeProviderType = null,
                        inputLevelDbfs = -90f,
                        isClientSilenced = false,
                        aecActive = false,
                        errorBanner = err ?: it.errorBanner
                    )
                }
                emitWakeReconcile(if (err != null) "SESSION_ERROR" else "SESSION_CLOSED")
            }
        )
    }

    private suspend fun startFullDuplexCaptureLoop() {
        speechInputEngine.startCaptureIfPermitted(
            scope = scope,
            isSessionActive = { _uiState.value.isSessionActive },
            isRestProvider = { _uiState.value.activeProviderType?.isRestTextProvider == true },
            isStreamingLiveAudio = { isPttStreaming.get() },
            isAutoEndpointActive = { pttPromotedToTap.get() && isPttStreaming.get() },
            isFromWakeHandover = { fromWakeHandoverFlag.get() },
            isPlaybackActive = {
                _uiState.value.voiceState == VoiceState.SPEAKING || speechOutputEngine.isPcmPlaying
            },
            isTtsSpeaking = { speechOutputEngine.isTtsSpeaking },
            playbackStartedElapsedMs = { speechOutputEngine.activePlaybackStartedElapsedMs() },
            onLiveAudioChunk = { bytes, rate ->
                coordinator.sendUserAudio(bytes, rate)
            },
            onEndpointReached = {
                scope.launch {
                    if (isPttStreaming.get() && pttPromotedToTap.get()) {
                        stopPushToTalk(explicitTapDone = false)
                    }
                }
            },
            onBargeInTriggered = {
                stateMachine.interruptSpeech("Near-end speaker barge-in")
                interruptPlaybackInternal(notifyProvider = true)
                transitionStage(VoiceStage.STANDBY, reason = "Interrupted by your voice")
                _uiState.update {
                    it.copy(
                        voiceState = VoiceState.IDLE,
                        statusNote = "Interrupted by your voice"
                    )
                }
            },
            onLevelTelemetry = { rms, floor, snr ->
                publishAudioTelemetry(rms, floor, snr)
            },
            onRecordingTelemetry = { silenced, dev ->
                _uiState.update {
                    it.copy(
                        isClientSilenced = silenced,
                        activeAudioDevice = dev ?: it.activeAudioDevice
                    )
                }
            },
            onAecChanged = { active ->
                _uiState.update { it.copy(aecActive = active) }
            }
        )
    }

    private suspend fun handleProviderEvent(
        event: ProviderEvent,
        settings: FridaySettings,
        readySignal: CompletableDeferred<Boolean>
    ) {
        val currentSessionId = stateMachine.current.sessionId
        when (event) {
            is ProviderEvent.Connected -> {
                val active = coordinator.activeProvider.value
                if (active?.type?.isRestTextProvider == true) {
                    sessionCoordinator.releaseRestProviderAudioIfNeeded()
                }
                if (!readySignal.isCompleted) readySignal.complete(true)
                val nextStage = if (_uiState.value.isPushToTalkActive) VoiceStage.LISTENING else VoiceStage.STANDBY
                transitionStage(nextStage, expectedSessionId = currentSessionId, reason = "Provider connected")
                _uiState.update {
                    it.copy(
                        activeProviderName = active?.name ?: coordinator.providerName,
                        activeProviderModel = active?.model,
                        activeProviderType = active?.type,
                        voiceState = if (it.isPushToTalkActive) VoiceState.LISTENING else VoiceState.IDLE,
                        statusNote = "Connected to ${active?.name ?: "Provider"}"
                    )
                }
                scheduleIdleDisconnectIfNeeded()
            }
            is ProviderEvent.FailoverOccurred -> {
                val notice = "Switched to ${event.toProviderName} (${event.fromProviderName} unavailable: ${event.reason})"
                _uiState.update {
                    it.copy(
                        failoverBanner = notice,
                        statusNote = notice
                    )
                }
                if (_uiState.value.activeProviderType?.isRestTextProvider == true) {
                    scope.launch {
                        speechOutputEngine.speakSingleAndAwait(
                            text = "Switched to ${event.toProviderName}.",
                            settings = settings
                        )
                    }
                }
            }
            is ProviderEvent.AudioChunk -> {
                sessionCoordinator.cancelIdleTimer()
                recordFirstResponseLatencyIfNeeded()
                val enqueued = speechOutputEngine.enqueuePcmAudio(
                    pcmBytes = event.pcm16Samples,
                    sampleRateHz = event.sampleRateHz,
                    sessionId = currentSessionId
                )
                if (enqueued) {
                    transitionStage(VoiceStage.SPEAKING, expectedSessionId = currentSessionId, reason = "Streaming audio")
                    _uiState.update {
                        if (it.voiceState != VoiceState.SPEAKING) {
                            it.copy(voiceState = VoiceState.SPEAKING, statusNote = "Speaking...")
                        } else it
                    }
                }
            }
            is ProviderEvent.TranscriptDelta -> {
                sessionCoordinator.cancelIdleTimer()
                if (event.isUser && isStopPhrase(event.text)) {
                    SafeLog.i(TAG, "Spoken stop phrase detected in live transcript")
                    interrupt()
                    scope.launch {
                        auditLogger.log(
                            AuditEvent(
                                category = "VOICE",
                                action = "SPOKEN_STOP",
                                summary = "Stopped active turn from live transcript",
                                riskLevel = RiskLevel.LOW,
                                outcome = "SUCCESS"
                            )
                        )
                    }
                    return
                }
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
                    _uiState.value.activeProviderType?.isRestTextProvider == true
                ) {
                    speechOutputEngine.enqueueTextDeltaForTts(
                        scope = scope,
                        delta = event.text,
                        isFinal = event.isFinal,
                        settings = settings,
                        sessionId = currentSessionId
                    ) {
                        transitionStage(VoiceStage.SPEAKING, expectedSessionId = currentSessionId, reason = "TTS streaming")
                        _uiState.update { it.copy(voiceState = VoiceState.SPEAKING, statusNote = "Speaking...") }
                    }
                }
            }
            is ProviderEvent.Interrupted -> {
                stateMachine.interruptSpeech("Server barge-in event")
                interruptPlaybackInternal(notifyProvider = false)
                transitionStage(
                    if (_uiState.value.isPushToTalkActive) VoiceStage.LISTENING else VoiceStage.STANDBY,
                    expectedSessionId = currentSessionId,
                    reason = "Barge-in detected"
                )
                _uiState.update {
                    it.copy(
                        voiceState = if (it.isPushToTalkActive) VoiceState.LISTENING else VoiceState.IDLE,
                        statusNote = "Barge-in detected"
                    )
                }
            }
            is ProviderEvent.TurnCompleted -> {
                speechOutputEngine.markServerTurnComplete()
                finalizeStreamingAssistantMessage()
                if (_uiState.value.activeProviderType?.isRestTextProvider == true) {
                    speechOutputEngine.flushRemainingTts(scope, settings)
                    if (!speechOutputEngine.isTtsSpeaking && speechOutputEngine.isBufferEmpty()) {
                        transitionStage(VoiceStage.STANDBY, expectedSessionId = currentSessionId, reason = "Turn complete")
                        _uiState.update {
                            if (it.isPushToTalkActive) it
                            else it.copy(voiceState = VoiceState.IDLE, statusNote = "Ready")
                        }
                        scheduleIdleDisconnectIfNeeded()
                    }
                } else if (!speechOutputEngine.hasPendingPcm && _uiState.value.voiceState != VoiceState.SPEAKING) {
                    transitionStage(VoiceStage.STANDBY, expectedSessionId = currentSessionId, reason = "Turn complete")
                    _uiState.update {
                        if (it.isPushToTalkActive) it
                        else it.copy(voiceState = VoiceState.IDLE, statusNote = "Ready")
                    }
                    scheduleIdleDisconnectIfNeeded()
                }
            }
            is ProviderEvent.Error -> {
                SafeLog.w(TAG, "Provider event error: ${event.message}")
                transitionStage(VoiceStage.STANDBY, expectedSessionId = currentSessionId, reason = event.message)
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
            is ProviderEvent.ToolCallRequested -> {
                scope.launch {
                    handleCloudToolCall(event)
                }
            }
            is ProviderEvent.SessionResumptionUpdated,
            is ProviderEvent.GoAwayReceived -> Unit
        }
    }

    private suspend fun <T> withCleanMicForAsr(block: suspend () -> T): T =
        speechInputEngine.withCleanMicForAsr(
            isSessionActive = { _uiState.value.isSessionActive && sessionCoordinator.isSessionJobActive },
            isRestProvider = { _uiState.value.activeProviderType?.isRestTextProvider == true },
            sessionPreviousAudioMode = sessionCoordinator.sessionPreviousAudioMode,
            sessionFocusRequest = sessionCoordinator.sessionFocusRequest,
            onRestoreCapture = { scope.launch { startFullDuplexCaptureLoop() } },
            block = block
        )

    private suspend fun startAsrTurn(
        wakeDetectedAtElapsedMs: Long = 0L,
        triggerSource: String = "PTT",
        preRollPcm16: ShortArray = ShortArray(0),
        stripWakePrefix: Boolean = false
    ) {
        val prevAsr = asrJob
        asrJob = null
        if (prevAsr?.isActive == true) {
            speechInputEngine.cancelAsrTurn()
            runCatching { prevAsr.cancelAndJoin() }
        }
        val (_, turnId) = stateMachine.beginNewTurn("ASR turn ($triggerSource)")
        val seq = asrTurnSeq.incrementAndGet()
        asrJob = scope.launch {
            var readyRecorded = false
            val settings = settingsRepository.settings.first()
            val asrLocale = settings.language.asrLocaleBcp47
            speechInputEngine.prewarmLocale(asrLocale)

            val outcome = withCleanMicForAsr {
                transitionStage(VoiceStage.LISTENING, expectedTurnId = turnId, reason = "ASR listening ($asrLocale)")
                _uiState.update {
                    it.copy(
                        voiceState = VoiceState.LISTENING,
                        isPushToTalkActive = true,
                        errorBanner = null,
                        statusNote = "Listening (${settings.language.label})..."
                    )
                }
                speechInputEngine.recognizeAsrTurn(
                    turnId = turnId,
                    localeBcp47 = asrLocale,
                    preRollPcm16 = preRollPcm16,
                    stripWakePrefix = stripWakePrefix,
                    expectedWakePhrase = settings.wakePhrase,
                    offlineOnly = settings.privateMode,
                    onPartialResult = { partial ->
                        if (asrTurnSeq.get() == seq) {
                            appendOrUpdateTranscript(
                                isUser = true,
                                delta = partial,
                                isFinal = false,
                                replaceStreaming = true
                            )
                        }
                    },
                    onRmsChangedDb = { rmsDb ->
                        if (asrTurnSeq.get() == seq) {
                            publishAudioTelemetry(
                                rms = rmsDb.coerceIn(-90f, 0f),
                                floor = _audioTelemetry.value.noiseFloorDbfs,
                                snr = _audioTelemetry.value.snrDb
                            )
                        }
                    },
                    onReadyForSpeech = {
                        if (!readyRecorded && wakeDetectedAtElapsedMs > 0L) {
                            readyRecorded = true
                            val wakeMs = (SystemClock.elapsedRealtime() - wakeDetectedAtElapsedMs).coerceAtLeast(1L)
                            latencyTracker.record(LatencyStage.WAKE_TO_LISTENING, wakeMs)
                            _uiState.update { it.copy(lastWakeToListeningMs = wakeMs) }
                            scope.launch {
                                auditLogger.log(
                                    AuditEvent(
                                        category = "VOICE",
                                        action = "WAKE_TO_LISTENING",
                                        summary = "$triggerSource handover ready in ${wakeMs} ms",
                                        riskLevel = RiskLevel.LOW,
                                        outcome = "SUCCESS"
                                    )
                                )
                            }
                        }
                    },
                    onCaptureTelemetry = { telemetry ->
                        if (asrTurnSeq.get() == seq) {
                            _audioTelemetry.value = _audioTelemetry.value.copy(
                                noiseFloorDbfs = telemetry.noiseFloorDbfs,
                                snrDb = telemetry.snrDb
                            )
                            val prev = _uiState.value
                            if (prev.isClientSilenced != telemetry.isClientSilenced ||
                                (telemetry.activeAudioDevice != null && telemetry.activeAudioDevice != prev.activeAudioDevice)
                            ) {
                                _uiState.update { state ->
                                    state.copy(
                                        isClientSilenced = telemetry.isClientSilenced,
                                        activeAudioDevice = telemetry.activeAudioDevice ?: state.activeAudioDevice,
                                        noiseFloorDbfs = telemetry.noiseFloorDbfs,
                                        snrDb = telemetry.snrDb
                                    )
                                }
                            }
                        }
                    }
                )
            }
            if (asrTurnSeq.get() != seq) return@launch
            pttPromotedToTap.set(false)
            _audioTelemetry.value = _audioTelemetry.value.copy(inputLevelDbfs = -90f)
            _uiState.update { it.copy(isPushToTalkActive = false, inputLevelDbfs = -90f) }

            val finalText = outcome.text?.trim().orEmpty()
            if (finalText.isNotEmpty()) {
                contextTracker.resetSilentTurns()
                processFinalUserUtterance(
                    rawUtterance = finalText,
                    fromVoice = true,
                    triggerSource = triggerSource,
                    asrUsedOnDevice = outcome.usedOnDevice
                )
            } else if (!isSilenceOnlyAsrOutcome(outcome)) {
                // Never swallow real recognition/permission/network/model errors during conversation (D-09).
                stopConversationListening("ASR_ERROR")
                transitionStage(VoiceStage.STANDBY, reason = "ASR error")
                _uiState.update {
                    it.copy(
                        voiceState = VoiceState.IDLE,
                        errorBanner = outcome.errorMessage ?: "Speech recognition failed",
                        statusNote = "Ready"
                    )
                }
                emitWakeReconcile("ASR_ERROR")
            } else {
                val silentCount = contextTracker.recordSilentTurn()
                if (conversationActive.get() && silentCount >= MAX_SILENT_CONVERSATION_TURNS) {
                    stopConversationListening("SILENT_TIMEOUT")
                    transitionStage(VoiceStage.STANDBY, reason = "Silent conversation timeout")
                    _uiState.update {
                        it.copy(
                            voiceState = VoiceState.IDLE,
                            errorBanner = null,
                            statusNote = "Ready"
                        )
                    }
                    emitWakeReconcile("SILENT_TIMEOUT")
                } else {
                    transitionStage(VoiceStage.STANDBY, reason = "ASR empty")
                    _uiState.update {
                        it.copy(
                            voiceState = VoiceState.IDLE,
                            errorBanner = if (conversationActive.get()) null else outcome.errorMessage,
                            statusNote = if (conversationActive.get()) "Conversation active — listening again" else "Ready"
                        )
                    }
                    if (!conversationActive.get()) {
                        emitWakeReconcile("ASR_EMPTY")
                    }
                }
                if (_uiState.value.isSessionActive) {
                    scheduleIdleDisconnectIfNeeded()
                }
            }
        }.also { job ->
            job.invokeOnCompletion { error ->
                if (error != null && error !is CancellationException && asrTurnSeq.get() == seq) {
                    SafeLog.e(TAG, "Voice turn failed; returning to wake listening", error)
                    pttPromotedToTap.set(false)
                    transitionStage(VoiceStage.STANDBY, reason = "ASR turn error")
                    _uiState.update {
                        it.copy(
                            voiceState = VoiceState.IDLE,
                            isPushToTalkActive = false,
                            inputLevelDbfs = -90f,
                            statusNote = "Ready",
                            errorBanner = error.message ?: "Voice turn failed"
                        )
                    }
                }
            }
        }
    }

    private suspend fun handleCloudToolCall(call: ProviderEvent.ToolCallRequested) {
        val tool = toolRegistry.findTool(call.name)
        if (tool == null) {
            val missingJson = buildJsonObject {
                put("success", false)
                put("error", "Tool '${call.name}' is not registered")
            }.toString()
            coordinator.sendToolResult(call.callId, missingJson)
            return
        }
        val outputJson = toolGateMutex.withLock {
            val settings = settingsRepository.settings.first()
            val taskToken = UUID.randomUUID().toString()
            stateMachine.registerBackgroundTask(
                ActiveTaskSummary(
                    turnId = stateMachine.current.turnId,
                    taskId = taskToken,
                    label = call.name,
                    cancelableOnBargeIn = false
                )
            )
            val report = try {
                conversationOrchestrator.executeCloudToolCall(
                    callId = call.callId,
                    toolName = call.name,
                    arguments = call.arguments,
                    settings = settings,
                    gateway = buildOrchestratorGateway(settings)
                )
            } finally {
                stateMachine.completeBackgroundTask(taskToken)
            }
            val stepResult = report.stepOutputs[call.callId]
            if (report.task.status == TaskStatus.CANCELLED) {
                appendOrUpdateTranscript(
                    isUser = false,
                    delta = report.spokenSummary,
                    isFinal = true,
                    replaceStreaming = false
                )
                transitionStage(VoiceStage.STANDBY, reason = "Cloud tool cancelled")
                _uiState.update {
                    it.copy(
                        voiceState = VoiceState.IDLE,
                        pendingConfirmation = null,
                        statusNote = "Cancelled"
                    )
                }
            } else if (!report.overallSuccess && stepResult == null) {
                appendOrUpdateTranscript(
                    isUser = false,
                    delta = report.spokenSummary,
                    isFinal = true,
                    replaceStreaming = false
                )
                transitionStage(VoiceStage.STANDBY, reason = "Cloud tool blocked/failed")
                _uiState.update {
                    it.copy(
                        voiceState = VoiceState.IDLE,
                        pendingConfirmation = null,
                        statusNote = "Ready"
                    )
                }
            }
            stepResult?.outputJson ?: buildJsonObject {
                put("success", false)
                put("cancelledByUser", report.task.status == TaskStatus.CANCELLED)
                put("error", report.spokenSummary)
            }.toString()
        }
        coordinator.sendToolResult(call.callId, outputJson)
    }

    private suspend fun executeLocalPlanViaOrchestrator(
        decision: IntentRouteDecision.LocalActionPlan,
        speakSummary: Boolean
    ) {
        val report = toolGateMutex.withLock {
            val settings = settingsRepository.settings.first()
            val taskToken = UUID.randomUUID().toString()
            stateMachine.registerBackgroundTask(
                ActiveTaskSummary(
                    turnId = stateMachine.current.turnId,
                    taskId = taskToken,
                    label = decision.steps.firstOrNull()?.capabilityId ?: "local_plan",
                    cancelableOnBargeIn = false
                )
            )
            val execReport = try {
                conversationOrchestrator.executeLocalIntent(
                    decision = decision,
                    settings = settings,
                    gateway = buildOrchestratorGateway(settings)
                ) { updatedTask ->
                    _uiState.update { state ->
                        val activeStep = updatedTask.steps.firstOrNull { !it.status.isTerminal }
                        if (activeStep != null) {
                            state.copy(statusNote = "Running ${activeStep.capability}...")
                        } else state
                    }
                }
            } finally {
                stateMachine.completeBackgroundTask(taskToken)
            }

            appendOrUpdateTranscript(
                isUser = false,
                delta = execReport.spokenSummary,
                isFinal = true,
                replaceStreaming = false
            )
            if (speakSummary) {
                transitionStage(VoiceStage.SPEAKING, reason = "Speaking local action result")
                _uiState.update { it.copy(voiceState = VoiceState.SPEAKING, statusNote = "Speaking...") }
                var bargedIn = false
                val bargeInJob = if (hasRecordAudioPermission() && !_uiState.value.isSessionActive) {
                    scope.launch {
                        speechInputEngine.monitorLocalTtsBargeIn(
                            isTtsSpeaking = { speechOutputEngine.isTtsSpeaking },
                            playbackStartedElapsedMs = { speechOutputEngine.activePlaybackStartedElapsedMs() },
                            onBargeInTriggered = {
                                bargedIn = true
                                ttsSpeechEngine.stop()
                            }
                        )
                    }
                } else null
                try {
                    speechOutputEngine.speakSingleAndAwait(execReport.spokenSummary, settings)
                } finally {
                    bargeInJob?.cancel()
                }
                if (bargedIn) {
                    transitionStage(VoiceStage.INTERRUPTING, reason = "Local TTS barge-in")
                    _uiState.update {
                        it.copy(
                            voiceState = VoiceState.IDLE,
                            pendingConfirmation = null,
                            statusNote = "Interrupted — listening..."
                        )
                    }
                    keepConversationListening()
                    return@withLock execReport
                }
            }
            transitionStage(VoiceStage.STANDBY, reason = "Local task complete (${execReport.task.status})")
            _uiState.update {
                it.copy(
                    voiceState = VoiceState.IDLE,
                    pendingConfirmation = null,
                    statusNote = if (execReport.task.status == TaskStatus.CANCELLED) "Cancelled" else "Ready"
                )
            }
            execReport
        }

        val startMs = endOfSpeechElapsedMs.get()
        if (startMs > 0L) {
            val localMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            latencyTracker.record(LatencyStage.END_OF_SPEECH_TO_LOCAL_ACTION, localMs)
            _uiState.update { it.copy(lastFirstAudioLatencyMs = localMs) }
        }
        if (_uiState.value.isSessionActive && _uiState.value.voiceState == VoiceState.IDLE) {
            scheduleIdleDisconnectIfNeeded()
        }
        SafeLog.i(TAG, "Orchestrator local task ${report.task.id}: status=${report.task.status}")
    }

    private fun buildOrchestratorGateway(settings: FridaySettings): StepAuthorizationGateway =
        object : StepAuthorizationGateway {
            override suspend fun chooseCandidate(
                task: AgentTask,
                step: TaskStep,
                tool: FridayTool,
                summary: String?,
                readBackPrompt: String?,
                candidates: List<ToolCandidate>
            ): ToolCandidate? {
                val chosen = awaitDisambiguationCandidate(
                    tool = tool,
                    summary = summary,
                    readBackPrompt = readBackPrompt,
                    candidates = candidates,
                    settings = settings
                ) ?: return null
                return candidates.firstOrNull { it.id == chosen.id }
            }

            override suspend fun requestConfirmation(
                task: AgentTask,
                step: TaskStep,
                tool: FridayTool,
                binding: AuthorizationBinding,
                readBackPrompt: String
            ): Pair<ConfirmationSource, String?>? =
                awaitRawConfirmationResponse(
                    tool = tool,
                    summary = binding.summary,
                    readBackPrompt = readBackPrompt,
                    settings = settings
                )
        }

    private fun immediateControlToLocalPlan(
        control: IntentRouteDecision.ImmediateControl
    ): IntentRouteDecision.LocalActionPlan? {
        val spec = when (control.action) {
            ImmediateControlAction.MUTE_AUDIO -> IntentStepSpec(
                capabilityId = "control_volume",
                arguments = buildJsonObject {
                    put("action", "mute")
                    put("stream", "media")
                },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW,
                summary = "Mute audio",
                confidence = 1.0f
            )
            ImmediateControlAction.UNMUTE_AUDIO -> IntentStepSpec(
                capabilityId = "control_volume",
                arguments = buildJsonObject {
                    put("action", "unmute")
                    put("stream", "media")
                },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW,
                summary = "Unmute audio",
                confidence = 1.0f
            )
            ImmediateControlAction.PAUSE_MEDIA -> IntentStepSpec(
                capabilityId = "control_media",
                arguments = buildJsonObject { put("action", "pause") },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW,
                summary = "Pause media",
                confidence = 1.0f
            )
            ImmediateControlAction.RESUME_MEDIA -> IntentStepSpec(
                capabilityId = "control_media",
                arguments = buildJsonObject { put("action", "play") },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW,
                summary = "Resume media",
                confidence = 1.0f
            )
            ImmediateControlAction.STOP_ALL,
            ImmediateControlAction.EMERGENCY_STOP -> return null
        }
        return IntentRouteDecision.LocalActionPlan(
            layer = IntentLayer.LAYER_1_IMMEDIATE_CONTROL,
            steps = listOf(spec),
            normalizedUtterance = control.normalizedUtterance,
            confidence = 1.0f,
            rationale = "Immediate local media/audio control"
        )
    }

    private suspend fun awaitDisambiguationCandidate(
        tool: FridayTool,
        summary: String?,
        readBackPrompt: String?,
        candidates: List<com.friday.assistant.tools.ToolCandidate>,
        settings: FridaySettings
    ): PendingCandidateUi? {
        val uiCandidates = candidates.map {
            PendingCandidateUi(
                id = it.id,
                displayTitle = it.displayTitle,
                subtitle = it.subtitle,
                patchedArgs = it.patchedArgs
            )
        }
        contextTracker.recordTurn(
            isUser = false,
            text = readBackPrompt ?: summary ?: "Select an option",
            listChoices = uiCandidates.map { "${it.displayTitle} (${it.subtitle})" }
        )

        val deferred = CompletableDeferred<GateDecision>()
        activeGateDeferred = deferred

        transitionStage(VoiceStage.CONFIRMING, reason = "Candidate disambiguation")
        _uiState.update {
            it.copy(
                voiceState = VoiceState.AWAITING_CONFIRMATION,
                pendingConfirmation = PendingConfirmationUi(
                    id = UUID.randomUUID().toString(),
                    toolName = tool.name,
                    actionCategory = tool.actionCategory,
                    riskLevel = tool.riskLevel,
                    summary = summary ?: "Select an option",
                    readBackText = readBackPrompt ?: "Please tap which option you want.",
                    readBackCompleted = false,
                    awaitingVoice = false,
                    candidates = uiCandidates
                ),
                statusNote = "Select contact"
            )
        }

        val prompt = readBackPrompt ?: summary
        if (!prompt.isNullOrBlank()) {
            scope.launch {
                speechOutputEngine.speakSingleAndAwait(prompt, settings)
            }
        }

        return try {
            val res = withTimeoutOrNull(CONFIRMATION_TIMEOUT_MS) { deferred.await() }
            (res as? GateDecision.CandidateSelected)?.candidate
        } finally {
            ttsSpeechEngine.stop()
            activeGateDeferred = null
            _uiState.update { it.copy(pendingConfirmation = null) }
        }
    }

    private suspend fun awaitRawConfirmationResponse(
        tool: FridayTool,
        summary: String,
        readBackPrompt: String,
        settings: FridaySettings
    ): Pair<ConfirmationSource, String?>? {
        val deferred = CompletableDeferred<GateDecision>()
        activeGateDeferred = deferred
        val confirmId = UUID.randomUUID().toString()

        transitionStage(VoiceStage.CONFIRMING, reason = "Awaiting explicit confirmation")
        _uiState.update {
            it.copy(
                voiceState = VoiceState.AWAITING_CONFIRMATION,
                pendingConfirmation = PendingConfirmationUi(
                    id = confirmId,
                    toolName = tool.name,
                    actionCategory = tool.actionCategory,
                    riskLevel = tool.riskLevel,
                    summary = summary,
                    readBackText = readBackPrompt,
                    readBackCompleted = false,
                    awaitingVoice = false
                ),
                statusNote = "Reading back before confirmation..."
            )
        }

        var voiceListenJob: Job? = null
        try {
            val speakJob = scope.launch {
                speechOutputEngine.speakSingleAndAwait(
                    text = readBackPrompt,
                    settings = settings,
                    flushQueue = true
                )
            }
            while (speakJob.isActive && !deferred.isCompleted) {
                delay(40L)
            }
            if (deferred.isCompleted) {
                speakJob.cancel()
                ttsSpeechEngine.stop()
            } else {
                val canListenVoice = settings.confirmationRules.allowVoiceConfirmationAfterReadback &&
                    hasRecordAudioPermission()
                _uiState.update { state ->
                    state.copy(
                        pendingConfirmation = state.pendingConfirmation?.copy(
                            readBackCompleted = true,
                            awaitingVoice = canListenVoice
                        ),
                        statusNote = if (canListenVoice) "Tap Confirm or say \"yes\"" else "Tap Confirm or Cancel"
                    )
                }

                if (canListenVoice) {
                    voiceListenJob = scope.launch {
                        val spoken = withCleanMicForAsr {
                            withTimeoutOrNull(8_000L) {
                                liveAsrSession.recognizeSingleTurn(
                                    localeBcp47 = settings.language.asrLocaleBcp47,
                                    onPartialResult = {},
                                    onRmsChangedDb = {}
                                )
                            }?.text?.trim()
                        }

                        if (!deferred.isCompleted && !spoken.isNullOrBlank()) {
                            val req = ConfirmationRequest(
                                actionCategory = tool.actionCategory,
                                riskLevel = tool.riskLevel,
                                summary = summary,
                                readBackCompleted = true,
                                isAssistantSpeaking = speechOutputEngine.isTtsSpeaking
                            )
                            val eval = ConfirmationPolicy.evaluateConfirmation(
                                request = req,
                                source = ConfirmationSource.USER_VOICE_AFTER_READBACK,
                                spokenPhrase = spoken
                            )
                            if (eval is ConfirmationDecision.Approved) {
                                deferred.complete(
                                    GateDecision.Confirmed(
                                        source = ConfirmationSource.USER_VOICE_AFTER_READBACK,
                                        spokenPhrase = spoken
                                    )
                                )
                            } else if (isNegativePhrase(spoken)) {
                                deferred.complete(GateDecision.Rejected("Declined by user voice"))
                            }
                        }
                    }
                }
            }

            val finalDecision = withTimeoutOrNull(CONFIRMATION_TIMEOUT_MS) { deferred.await() }
            return when (finalDecision) {
                is GateDecision.Confirmed -> finalDecision.source to finalDecision.spokenPhrase
                else -> null
            }
        } finally {
            voiceListenJob?.cancel()
            speechInputEngine.cancelAsrTurn()
            speechInputEngine.releaseAsrMicHold()
            ttsSpeechEngine.stop()
            activeGateDeferred = null
            _uiState.update { it.copy(pendingConfirmation = null) }
        }
    }

    private fun isNegativePhrase(phrase: String): Boolean {
        val norm = phrase.trim().lowercase().replace(Regex("[^a-z0-9\\s']"), "")
        return norm in setOf("no", "nope", "cancel", "stop", "don't", "dont", "abort", "nahi", "mat karo")
    }

    internal fun isStopPhrase(phrase: String): Boolean = isStopCommand(phrase)

    private suspend fun interruptPlaybackInternal(notifyProvider: Boolean) {
        speechOutputEngine.flushImmediate(suppressRemainingTurnAudio = notifyProvider)
        if (notifyProvider) {
            coordinator.interrupt()
        }
    }

    private fun finalizeStreamingAssistantMessage() {
        var finalizedText: String? = null
        var pathLabel = ""
        _uiState.update { state ->
            val current = state.messages.toMutableList()
            val lastIdx = current.indexOfLast { !it.isUser && it.isStreaming }
            if (lastIdx >= 0) {
                val cleaned = current[lastIdx].text.trim()
                current[lastIdx] = current[lastIdx].copy(
                    text = cleaned,
                    isStreaming = false
                )
                finalizedText = cleaned
                pathLabel = state.lastPathLabel.orEmpty()
                state.copy(messages = current)
            } else {
                state
            }
        }
        finalizedText?.takeIf { it.isNotBlank() }?.let { text ->
            contextTracker.recordTurn(isUser = false, text = text)
            scope.launch {
                memoryStore.saveHistoryTurn(
                    sessionId = historySessionId,
                    isUser = false,
                    text = text,
                    pathLabel = pathLabel
                )
            }
        }
    }

    private fun appendOrUpdateTranscript(
        isUser: Boolean,
        delta: String,
        isFinal: Boolean,
        replaceStreaming: Boolean
    ) {
        if (delta.isEmpty() && !isFinal) return
        var finalizedToPersist: String? = null
        var pathLabel = ""
        _uiState.update { state ->
            val current = state.messages.toMutableList()
            val last = current.lastOrNull()
            if (last != null && last.isUser == isUser && last.isStreaming) {
                val nextText = when {
                    replaceStreaming && delta.isNotBlank() -> delta.trim()
                    delta.isNotEmpty() -> (last.text + delta)
                    else -> last.text
                }
                val finalText = if (isFinal) nextText.trim() else nextText
                current[current.lastIndex] = last.copy(
                    text = finalText,
                    isStreaming = !isFinal
                )
                if (isFinal && finalText.isNotBlank()) {
                    finalizedToPersist = finalText
                    pathLabel = state.lastPathLabel.orEmpty()
                }
            } else if (delta.isNotBlank()) {
                val finalText = if (isFinal) delta.trim() else delta
                current += ConversationMessage(
                    isUser = isUser,
                    text = finalText,
                    isStreaming = !isFinal
                )
                if (isFinal) {
                    finalizedToPersist = finalText
                    pathLabel = state.lastPathLabel.orEmpty()
                }
            }
            if (current.size > 60) {
                current.subList(0, current.size - 60).clear()
            }
            state.copy(messages = current)
        }
        finalizedToPersist?.let { text ->
            if (!isUser) {
                contextTracker.recordTurn(isUser = false, text = text)
            }
            scope.launch {
                memoryStore.saveHistoryTurn(
                    sessionId = historySessionId,
                    isUser = isUser,
                    text = text,
                    pathLabel = pathLabel
                )
            }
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

    private fun scheduleIdleDisconnectIfNeeded() {
        sessionCoordinator.scheduleIdleDisconnect(
            scope = scope,
            canDisconnect = {
                _uiState.value.isSessionActive &&
                    !_uiState.value.isPushToTalkActive &&
                    _uiState.value.voiceState == VoiceState.IDLE
            },
            onIdleDisconnected = {
                isPttStreaming.set(false)
                _uiState.update {
                    it.copy(
                        isSessionActive = false,
                        isPushToTalkActive = false,
                        voiceState = VoiceState.IDLE,
                        activeProviderName = null,
                        activeProviderModel = null,
                        activeProviderType = null,
                        inputLevelDbfs = -90f,
                        isClientSilenced = false,
                        aecActive = false,
                        statusNote = "Disconnected after 90s idle"
                    )
                }
            }
        )
    }

    private fun publishAudioTelemetry(rms: Float, floor: Float, snr: Float) {
        _audioTelemetry.value = AudioTelemetryUi(
            inputLevelDbfs = rms,
            noiseFloorDbfs = floor,
            snrDb = snr
        )
        val now = SystemClock.elapsedRealtime()
        if (now - lastUiRmsPublishMs >= 250L) {
            lastUiRmsPublishMs = now
            _uiState.update { it.copy(inputLevelDbfs = rms, noiseFloorDbfs = floor, snrDb = snr) }
        }
    }

    internal enum class PttReleaseAction {
        IGNORE_NOT_ACTIVE,
        PROMOTE_TO_TAP_TO_TALK,
        FINISH_ASR_TURN,
        FINISH_LIVE_AUDIO_TURN
    }

    companion object {
        private const val TAG = "VoiceController"
        private const val CONFIRMATION_TIMEOUT_MS = 30_000L
        private const val MAX_SILENT_CONVERSATION_TURNS = 3
        internal const val QUICK_TAP_PROMOTE_MS = 450L
        private val STOP_PHRASES = setOf(
            "stop",
            "stop friday",
            "stop atomic",
            "end conversation",
            "end the conversation",
            "stop conversation",
            "goodbye",
            "bye friday",
            "bye atomic",
            "hey friday stop",
            "hey atomic stop",
            "friday stop",
            "atomic stop",
            "cancel",
            "cancel friday",
            "cancel atomic",
            "stop listening",
            "stop talking",
            "quiet",
            "be quiet",
            "shut up",
            "ruko",
            "band karo"
        )

        internal fun decidePttReleaseAction(
            isPushToTalkActive: Boolean,
            usedAsr: Boolean,
            heldDurationMs: Long,
            hasHeardSpeech: Boolean,
            explicitTapDone: Boolean
        ): PttReleaseAction = when {
            !isPushToTalkActive -> PttReleaseAction.IGNORE_NOT_ACTIVE
            !usedAsr -> PttReleaseAction.FINISH_LIVE_AUDIO_TURN
            explicitTapDone -> PttReleaseAction.FINISH_ASR_TURN
            heldDurationMs < QUICK_TAP_PROMOTE_MS && !hasHeardSpeech -> PttReleaseAction.PROMOTE_TO_TAP_TO_TALK
            else -> PttReleaseAction.FINISH_ASR_TURN
        }

        internal fun isSilenceOnlyAsrOutcome(outcome: AsrRecognitionOutcome): Boolean {
            if (!outcome.text.isNullOrBlank()) return false
            val code = outcome.errorCode
            if (code == android.speech.SpeechRecognizer.ERROR_NO_MATCH ||
                code == android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            ) return true
            val msg = outcome.errorMessage?.lowercase()?.trim().orEmpty()
            return msg.isEmpty() || msg == "didn't catch any speech" || msg == "no speech detected"
        }

        fun isStopCommand(phrase: String): Boolean {
            val norm = phrase.trim().lowercase()
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            return norm in STOP_PHRASES
        }
    }
}
