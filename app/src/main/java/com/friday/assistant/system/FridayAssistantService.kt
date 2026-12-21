package com.friday.assistant.system

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.friday.assistant.MainActivity
import com.friday.assistant.R
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.settings.BatteryMode
import com.friday.assistant.settings.FridaySettings
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.voice.LiveAsrSession
import com.friday.assistant.voice.TtsSpeechEngine
import com.friday.assistant.voice.VoiceConversationController
import com.friday.assistant.voice.VoiceState
import com.friday.assistant.wake.SherpaWakeWordEngine
import com.friday.assistant.wake.WakeBatteryMode
import com.friday.assistant.wake.WakeBatteryPolicy
import com.friday.assistant.wake.WakePolicyInput
import com.friday.assistant.wake.WakeRuntimeRegistry
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

@AndroidEntryPoint
class FridayAssistantService : Service() {

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var wakeWordEngine: SherpaWakeWordEngine

    @Inject
    lateinit var wakeRuntimeRegistry: WakeRuntimeRegistry

    @Inject
    lateinit var voiceController: VoiceConversationController

    @Inject
    lateinit var liveAsrSession: LiveAsrSession

    @Inject
    lateinit var ttsSpeechEngine: TtsSpeechEngine

    @Inject
    lateinit var floatingStopOverlayManager: FloatingStopOverlayManager

    @Inject
    lateinit var auditLogger: AuditLogger

    @Inject
    lateinit var accessibilityBridgeState: AccessibilityBridgeState

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val wakePolicyMutex = Mutex()
    private val screenInteractiveFlow = MutableStateFlow(true)
    private val chargingFlow = MutableStateFlow(false)
    private val audioModeFlow = MutableStateFlow(AudioManager.MODE_NORMAL)
    private val reconcileRequests = MutableSharedFlow<String>(extraBufferCapacity = 32)

    private var stateReceiver: BroadcastReceiver? = null
    private var modeListener: AudioManager.OnModeChangedListener? = null
    private var isForegrounded = false
    private var conversationWakeLock: PowerManager.WakeLock? = null
    private var conversationWakeLockRenewAtMs: Long = 0L
    private var previousInputAudioMode: Int? = null
    private var currentNotificationSummary = "Initializing..."

    @Volatile
    private var isServiceDestroyed = false

    @Volatile
    private var wakeHandoverInProgress = false

    override fun onCreate() {
        super.onCreate()
        isServiceDestroyed = false
        createNotificationChannel()
        WakeRecoveryNotifier.clear(this)

        val pm = getSystemService(PowerManager::class.java)
        screenInteractiveFlow.value = pm?.isInteractive ?: true

        val bm = getSystemService(BatteryManager::class.java)
        chargingFlow.value = bm?.isCharging ?: false

        val am = getSystemService(AudioManager::class.java)
        audioModeFlow.value = am?.mode ?: AudioManager.MODE_NORMAL
        modeListener = AudioManager.OnModeChangedListener { newMode ->
            audioModeFlow.value = newMode
        }.also { listener ->
            am?.addOnModeChangedListener(mainExecutor, listener)
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        stateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_ON -> screenInteractiveFlow.value = true
                    Intent.ACTION_SCREEN_OFF -> screenInteractiveFlow.value = false
                    Intent.ACTION_POWER_CONNECTED -> chargingFlow.value = true
                    Intent.ACTION_POWER_DISCONNECTED -> chargingFlow.value = false
                }
            }
        }.also { registerReceiver(it, filter) }

        val snapshot = OxygenOsGuideHelper.inspect(this)
        accessibilityBridgeState.syncSettingsStatus(snapshot.isAccessibilityEnabled)

        wakeRuntimeRegistry.update {
            it.copy(
                isServiceRunning = true,
                isScreenInteractive = screenInteractiveFlow.value,
                isCharging = chargingFlow.value,
                requiresUserResume = false,
                resumeGuidance = null
            )
        }

        // Bluetooth communication mode (SCO/BLE) is managed per active turn by SpeechInputEngine /
        // SessionCoordinator so idle wake standby never hijacks media/A2DP routing (D-07).
        startCollectors()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!hasRecordAudioPermission()) {
            SafeLog.w(TAG, "Cannot start microphone FGS without RECORD_AUDIO permission")
            wakeRuntimeRegistry.update {
                it.copy(
                    isServiceRunning = false,
                    isWakeListening = false,
                    requiresUserResume = true,
                    resumeGuidance = "Microphone permission required for wake listening",
                    statusMessage = "Microphone permission required"
                )
            }
            stopSelf()
            return START_NOT_STICKY
        }

        if (!ensureForegroundNotification(currentNotificationSummary)) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_STOP_WAKE -> {
                serviceScope.launch {
                    SafeLog.i(TAG, "[LIFECYCLE] ACTION_STOP_WAKE: explicitly disabling assistant wake listening")
                    settingsRepository.update { it.copy(wakeWordEnabled = false) }
                    wakeWordEngine.stop()
                    stopForegroundAndSelf("Wake listener stopped")
                }
            }
            ACTION_TOGGLE_WAKE -> {
                serviceScope.launch {
                    val current = settingsRepository.settings.first()
                    settingsRepository.update { it.copy(wakeWordEnabled = !current.wakeWordEnabled) }
                    requestReconcile("TOGGLE_WAKE")
                }
            }
            ACTION_TRIGGER_LISTEN -> {
                val source = intent.getStringExtra(EXTRA_TRIGGER_SOURCE) ?: "SERVICE"
                serviceScope.launch {
                    voiceController.startWakeTriggeredTurn(triggerSource = source)
                }
            }
            ACTION_STOP_TASK -> {
                serviceScope.launch {
                    SafeLog.i(TAG, "[LIFECYCLE] ACTION_STOP_TASK: stopping active conversation, preserving wake service")
                    voiceController.interrupt()
                    requestReconcile("NOTIFICATION_STOP")
                    auditLogger.log(
                        AuditEvent(
                            category = "VOICE",
                            action = "NOTIFICATION_STOP",
                            summary = "Stopped active turn from service notification",
                            riskLevel = RiskLevel.LOW,
                            outcome = "SUCCESS"
                        )
                    )
                }
            }
            ACTION_START_WAKE,
            ACTION_SYNC_SETTINGS,
            null -> {
                requestReconcile(intent?.action ?: "START_NULL")
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isServiceDestroyed = true
        stateReceiver?.let { runCatching { unregisterReceiver(it) } }
        stateReceiver = null
        modeListener?.let { listener ->
            runCatching { getSystemService(AudioManager::class.java)?.removeOnModeChangedListener(listener) }
        }
        modeListener = null
        floatingStopOverlayManager.setVisible(false)
        serviceScope.cancel()
        wakeWordEngine.cancelCapture()
        releaseConversationWakeLock()
        previousInputAudioMode?.let { previous ->
            val audio = getSystemService(AudioManager::class.java)
            if (audio.mode == AudioManager.MODE_IN_COMMUNICATION) {
                runCatching { audio.clearCommunicationDevice(); audio.mode = previous }
            }
        }
        previousInputAudioMode = null
        wakeRuntimeRegistry.update {
            it.copy(
                isServiceRunning = false,
                isWakeListening = false,
                isPausedForTurn = false,
                statusMessage = "Wake listener inactive"
            )
        }
        FridayWidgetProvider.updateAllWidgets(this, "Ready • Tap Talk", wakeActive = false)
        FridayTileService.requestTileSync(this)
        super.onDestroy()
    }

    private fun startCollectors() {
        serviceScope.launch { ttsSpeechEngine.prewarm() }

        // Event-driven unconditional reconciliation triggers (never blocked by distinctUntilChanged).
        serviceScope.launch {
            reconcileRequests.collect { reason ->
                reconcileWakePolicy(reason)
            }
        }
        serviceScope.launch {
            voiceController.wakeReconcileEvents.collect { reason ->
                requestReconcile("CTRL:$reason")
            }
        }
        serviceScope.launch {
            wakeWordEngine.diagnostics
                .map { it.isCapturing }
                .distinctUntilChanged()
                .collect { capturing ->
                    if (!capturing && !wakeHandoverInProgress && !isServiceDestroyed) {
                        requestReconcile("CAPTURE_EXITED")
                    }
                }
        }

        // Recover Sherpa capture loop with bounded exponential backoff if ended unexpectedly (D-12, D-13).
        // Ground truth is shouldCaptureWakeNow(settings) && !wakeWordEngine.diagnostics.value.isCapturing;
        // do NOT skip recovery merely because wakeRuntimeRegistry.isWakeListening is stale false.
        serviceScope.launch {
            var recoveryBackoffMs = 1_000L
            while (isActive) {
                delay(recoveryBackoffMs)
                renewConversationWakeLockIfNeeded()
                if (wakeHandoverInProgress || isServiceDestroyed) {
                    recoveryBackoffMs = 1_000L
                    continue
                }
                val recoveredOrHealthy = reconcileWakePolicy("WATCHDOG")
                recoveryBackoffMs = if (recoveredOrHealthy) {
                    1_000L
                } else {
                    (recoveryBackoffMs * 2L).coerceAtMost(30_000L)
                }
            }
        }

        // Prewarm active language cache for fast wake-to-listening handover
        serviceScope.launch {
            val settings = settingsRepository.settings.first()
            liveAsrSession.prewarmLocale(settings.language.bcp47)
        }

        // Handle Sherpa wake detections -> guard handover -> trigger ASR immediately (no audit block) (D-12)
        serviceScope.launch {
            wakeWordEngine.detections.collect { event ->
                SafeLog.i(TAG, "[LIFECYCLE] Wake detection received: '${event.keyword}'")
                wakeHandoverInProgress = true
                try {
                    wakeRuntimeRegistry.update {
                        it.copy(
                            isWakeListening = false,
                            isPausedForTurn = true,
                            lastWakeKeyword = event.keyword,
                            lastWakeAtMs = event.detectedAtElapsedMs,
                            statusMessage = "Wake detected — listening..."
                        )
                    }
                    serviceScope.launch {
                        auditLogger.log(
                            AuditEvent(
                                category = "VOICE",
                                action = "WAKE_DETECTED",
                                summary = "Wake word '${event.keyword}' detected",
                                riskLevel = RiskLevel.LOW,
                                outcome = "SUCCESS"
                            )
                        )
                    }
                    // startWakeTriggeredTurn stops wake engine and drains the pre-roll PCM atomically.
                    voiceController.startWakeTriggeredTurn(
                        detectedAtElapsedMs = event.detectedAtElapsedMs,
                        triggerSource = "WAKE_WORD"
                    )
                } finally {
                    wakeHandoverInProgress = false
                    requestReconcile("WAKE_HANDOVER_FINISHED")
                }
            }
        }

        // Reactively enforce BatteryMode, screen state, telephony mode, and voice turn state
        serviceScope.launch {
            combine(
                settingsRepository.settings,
                voiceController.uiState,
                screenInteractiveFlow,
                chargingFlow,
                audioModeFlow
            ) { settings, voiceUi, screenOn, charging, audioMode ->
                val holdsSessionMic = voiceUi.isSessionActive &&
                    voiceUi.activeProviderType?.isRestTextProvider != true
                PolicySample(
                    settings = settings,
                    voiceState = voiceUi.voiceState,
                    holdsSessionMic = holdsSessionMic,
                    isPushToTalkActive = voiceUi.isPushToTalkActive,
                    hasPendingConfirmation = voiceUi.pendingConfirmation != null,
                    screenOn = screenOn,
                    charging = charging,
                    audioMode = audioMode,
                    isConversationActive = voiceUi.isConversationActive
                )
            }.distinctUntilChanged().collect { sample ->
                if (sample.isConversationActive) {
                    acquireOrRenewConversationWakeLock()
                } else {
                    releaseConversationWakeLock()
                }
                floatingStopOverlayManager.setVisible(
                    sample.isConversationActive || sample.voiceState != VoiceState.IDLE || sample.hasPendingConfirmation
                )
                reconcileWakePolicy("POLICY_STATE_CHANGE")
            }
        }
    }

    private fun requestReconcile(reason: String) {
        reconcileRequests.tryEmit(reason)
    }

    private suspend fun reconcileWakePolicy(reason: String): Boolean {
        if (isServiceDestroyed) return true
        val result = wakePolicyMutex.withLock {
            if (isServiceDestroyed) return@withLock null
            val settings = settingsRepository.settings.first()
            val freshUi = voiceController.uiState.value
            val holdsSessionMic = freshUi.isSessionActive &&
                freshUi.activeProviderType?.isRestTextProvider != true
            val freshBusy = wakeHandoverInProgress ||
                freshUi.isConversationActive || freshUi.voiceState != VoiceState.IDLE ||
                holdsSessionMic ||
                freshUi.isPushToTalkActive ||
                freshUi.pendingConfirmation != null
            val freshInCall = audioModeFlow.value == AudioManager.MODE_IN_CALL ||
                audioModeFlow.value == AudioManager.MODE_RINGTONE
            val freshDecision = WakeBatteryPolicy.evaluate(
                WakePolicyInput(
                    wakeWordEnabled = settings.wakeWordEnabled,
                    hasMicPermission = hasRecordAudioPermission(),
                    batteryMode = settings.batteryMode.toWakeMode(),
                    isScreenInteractive = screenInteractiveFlow.value,
                    isCharging = chargingFlow.value,
                    isBusyWithVoiceTurn = freshBusy,
                    isInTelephonyCall = freshInCall
                )
            )
            val wasCapturing = wakeWordEngine.diagnostics.value.isCapturing
            if (freshDecision.shouldCaptureWakeAudio) {
                if (!wasCapturing) {
                    SafeLog.i(
                        TAG,
                        "[LIFECYCLE] reconcile($reason): starting wake capture (phrase='${settings.wakePhrase}', " +
                            "threads=${freshDecision.numThreads}, screenOn=${screenInteractiveFlow.value})"
                    )
                }
                wakeWordEngine.startIfPermitted(
                    keyword = settings.wakePhrase,
                    sensitivity = settings.wakeSensitivity,
                    numThreads = freshDecision.numThreads,
                    canStart = { !wakeHandoverInProgress && shouldCaptureWakeNow(settings) }
                )
            } else {
                if (wasCapturing) {
                    SafeLog.i(
                        TAG,
                        "[LIFECYCLE] reconcile($reason): pausing wake capture (busy=$freshBusy, " +
                            "enabled=${settings.wakeWordEnabled}, inCall=$freshInCall)"
                    )
                }
                wakeWordEngine.stop()
            }
            Triple(freshDecision, freshUi, freshBusy)
        } ?: return true

        val (decision, ui, isBusy) = result
        val actualCapturing = wakeWordEngine.diagnostics.value.isCapturing
        val settings = settingsRepository.settings.first()
        val summaryText = when {
            ui.voiceState == VoiceState.LISTENING -> "Listening..."
            ui.voiceState == VoiceState.THINKING -> "Thinking..."
            ui.voiceState == VoiceState.SPEAKING -> "Speaking..."
            ui.voiceState == VoiceState.AWAITING_CONFIRMATION -> "Awaiting confirmation"
            decision.shouldCaptureWakeAudio && !actualCapturing -> "Recovering wake listener..."
            else -> decision.reason
        }

        wakeRuntimeRegistry.update {
            it.copy(
                isServiceRunning = true,
                isWakeListening = decision.shouldCaptureWakeAudio && actualCapturing,
                isPausedForTurn = isBusy,
                isScreenInteractive = screenInteractiveFlow.value,
                isCharging = chargingFlow.value,
                batteryModeName = settings.batteryMode.name,
                statusMessage = summaryText,
                numThreads = decision.numThreads,
                requiresUserResume = false,
                resumeGuidance = null
            )
        }

        updateNotification(summaryText, wakeListening = decision.shouldCaptureWakeAudio && actualCapturing)
        FridayWidgetProvider.updateAllWidgets(
            context = this@FridayAssistantService,
            statusText = summaryText,
            wakeActive = decision.shouldCaptureWakeAudio && actualCapturing
        )
        FridayTileService.requestTileSync(this@FridayAssistantService)

        if (!decision.shouldRunService && !isBusy) {
            stopForegroundAndSelf(decision.reason)
        }
        return !decision.shouldCaptureWakeAudio || actualCapturing
    }

    private fun shouldCaptureWakeNow(settings: FridaySettings): Boolean {
        if (wakeHandoverInProgress) return false
        val ui = voiceController.uiState.value
        val busy = ui.isConversationActive || ui.voiceState != VoiceState.IDLE ||
            (ui.isSessionActive && ui.activeProviderType?.isRestTextProvider != true) ||
            ui.isPushToTalkActive ||
            ui.pendingConfirmation != null
        val inCall = audioModeFlow.value == AudioManager.MODE_IN_CALL ||
            audioModeFlow.value == AudioManager.MODE_RINGTONE
        return WakeBatteryPolicy.evaluate(
            WakePolicyInput(
                wakeWordEnabled = settings.wakeWordEnabled,
                hasMicPermission = hasRecordAudioPermission(),
                batteryMode = settings.batteryMode.toWakeMode(),
                isScreenInteractive = screenInteractiveFlow.value,
                isCharging = chargingFlow.value,
                isBusyWithVoiceTurn = busy,
                isInTelephonyCall = inCall
            )
        ).shouldCaptureWakeAudio
    }

    private fun acquireOrRenewConversationWakeLock() {
        val lock = conversationWakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Friday:Conversation")
            .apply { setReferenceCounted(false) }
            .also { conversationWakeLock = it }
        val now = SystemClock.elapsedRealtime()
        if (!lock.isHeld || now >= conversationWakeLockRenewAtMs) {
            lock.acquire(CONVERSATION_WAKELOCK_TIMEOUT_MS)
            conversationWakeLockRenewAtMs = now + CONVERSATION_WAKELOCK_RENEW_MS
        }
    }

    private fun renewConversationWakeLockIfNeeded() {
        val lock = conversationWakeLock ?: return
        if (lock.isHeld && SystemClock.elapsedRealtime() >= conversationWakeLockRenewAtMs) {
            lock.acquire(CONVERSATION_WAKELOCK_TIMEOUT_MS)
            conversationWakeLockRenewAtMs = SystemClock.elapsedRealtime() + CONVERSATION_WAKELOCK_RENEW_MS
        }
    }

    private fun releaseConversationWakeLock() {
        runCatching {
            if (conversationWakeLock?.isHeld == true) {
                conversationWakeLock?.release()
            }
        }
        conversationWakeLock = null
        conversationWakeLockRenewAtMs = 0L
    }

    private fun ensureForegroundNotification(summary: String): Boolean {
        if (isForegrounded) return true
        currentNotificationSummary = summary
        val notification = buildNotification(summary, wakeListening = false)
        return try {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
            isForegrounded = true
            true
        } catch (restricted: ForegroundServiceStartNotAllowedException) {
            SafeLog.w(TAG, "[LIFECYCLE] startForeground(mic) denied by OS: ${restricted.message}")
            wakeRuntimeRegistry.update {
                it.copy(
                    isServiceRunning = false,
                    isWakeListening = false,
                    requiresUserResume = true,
                    resumeGuidance = "Open Friday once to resume background microphone listening",
                    statusMessage = "Paused by Android — open Friday to resume"
                )
            }
            false
        } catch (sec: SecurityException) {
            SafeLog.w(TAG, "[LIFECYCLE] startForeground(mic) SecurityException: ${sec.message}")
            wakeRuntimeRegistry.update {
                it.copy(
                    isServiceRunning = false,
                    isWakeListening = false,
                    requiresUserResume = true,
                    resumeGuidance = "Grant microphone permission and open Friday to resume",
                    statusMessage = "Microphone permission required"
                )
            }
            false
        }
    }

    private fun updateNotification(summary: String, wakeListening: Boolean) {
        currentNotificationSummary = summary
        if (!isForegrounded) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(summary, wakeListening))
    }

    private fun stopForegroundAndSelf(reason: String) {
        SafeLog.i(TAG, "Stopping FridayAssistantService: $reason")
        floatingStopOverlayManager.setVisible(false)
        if (isForegrounded) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            isForegrounded = false
        }
        stopSelf()
    }

    private fun buildNotification(summary: String, wakeListening: Boolean): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            1,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val listenPending = PendingIntent.getForegroundService(
            this,
            2,
            buildIntent(this, ACTION_TRIGGER_LISTEN, triggerSource = "NOTIFICATION"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPending = PendingIntent.getForegroundService(
            this,
            3,
            buildIntent(this, ACTION_STOP_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleWakePending = PendingIntent.getForegroundService(
            this,
            4,
            buildIntent(this, ACTION_TOGGLE_WAKE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_friday_tile)
            .setContentTitle("Friday Assistant")
            .setContentText(summary)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, "Listen", listenPending)
            .addAction(0, "Stop", stopPending)
            .addAction(0, if (wakeListening) "Pause Wake" else "Resume Wake", toggleWakePending)
            .build()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Friday Voice & Wake Service",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Active microphone listener for wake word and voice actions."
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun BatteryMode.toWakeMode(): WakeBatteryMode = when (this) {
        BatteryMode.BALANCED -> WakeBatteryMode.BALANCED
        BatteryMode.LOW_LATENCY -> WakeBatteryMode.LOW_LATENCY
        BatteryMode.BATTERY_SAVER -> WakeBatteryMode.BATTERY_SAVER
    }

    private data class PolicySample(
        val settings: FridaySettings,
        val voiceState: VoiceState,
        val holdsSessionMic: Boolean,
        val isPushToTalkActive: Boolean,
        val hasPendingConfirmation: Boolean,
        val screenOn: Boolean,
        val charging: Boolean,
        val audioMode: Int,
        val isConversationActive: Boolean
    )

    companion object {
        private const val TAG = "FridayAssistantSvc"
        private const val CHANNEL_ID = "friday_assistant_channel"
        private const val NOTIFICATION_ID = 4101
        private const val CONVERSATION_WAKELOCK_TIMEOUT_MS = 10 * 60_000L
        private const val CONVERSATION_WAKELOCK_RENEW_MS = 5 * 60_000L

        const val ACTION_START_WAKE = "com.friday.assistant.action.START_WAKE"
        const val ACTION_STOP_WAKE = "com.friday.assistant.action.STOP_WAKE"
        const val ACTION_TOGGLE_WAKE = "com.friday.assistant.action.TOGGLE_WAKE"
        const val ACTION_SYNC_SETTINGS = "com.friday.assistant.action.SYNC_SETTINGS"
        const val ACTION_TRIGGER_LISTEN = "com.friday.assistant.action.TRIGGER_LISTEN"
        const val ACTION_STOP_TASK = "com.friday.assistant.action.STOP_TASK"
        const val EXTRA_TRIGGER_SOURCE = "trigger_source"

        fun buildIntent(
            context: Context,
            action: String,
            triggerSource: String? = null
        ): Intent = Intent(context, FridayAssistantService::class.java).apply {
            this.action = action
            if (triggerSource != null) {
                putExtra(EXTRA_TRIGGER_SOURCE, triggerSource)
            }
        }

        fun tryStartOrSync(context: Context): Boolean {
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasMic) return false
            return try {
                context.startForegroundService(buildIntent(context, ACTION_SYNC_SETTINGS))
                true
            } catch (restricted: ForegroundServiceStartNotAllowedException) {
                SafeLog.w(TAG, "Background microphone FGS start restricted by Android: ${restricted.message}")
                runCatching {
                    val ep = EntryPointAccessors.fromApplication(
                        context.applicationContext,
                        FridaySystemEntryPoint::class.java
                    )
                    val msg = "Android restricted background microphone start. Tap Resume Wake to re-enable."
                    ep.wakeRuntimeRegistry().update {
                        it.copy(requiresUserResume = true, resumeGuidance = msg, statusMessage = "Tap Resume Wake")
                    }
                    WakeRecoveryNotifier.postResumeNotification(context, msg)
                }
                false
            } catch (t: Throwable) {
                SafeLog.w(TAG, "Unable to start/sync FridayAssistantService from current state: ${t.message}")
                false
            }
        }

        fun startOrSync(context: Context) {
            tryStartOrSync(context)
        }

        fun stopService(context: Context) {
            runCatching {
                context.stopService(Intent(context, FridayAssistantService::class.java))
            }
        }
    }
}
