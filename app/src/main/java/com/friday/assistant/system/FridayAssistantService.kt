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
import android.media.AudioDeviceInfo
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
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

    private var stateReceiver: BroadcastReceiver? = null
    private var modeListener: AudioManager.OnModeChangedListener? = null
    private var isForegrounded = false
    private var conversationWakeLock: PowerManager.WakeLock? = null
    private var conversationWakeLockRenewAtMs: Long = 0L
    private var previousInputAudioMode: Int? = null
    private var currentNotificationSummary = "Initializing..."

    @Volatile
    private var isServiceDestroyed = false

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

        selectHeadsetInput()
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

        ensureForegroundNotification(currentNotificationSummary)

        when (intent?.action) {
            ACTION_STOP_WAKE -> {
                serviceScope.launch {
                    settingsRepository.update { it.copy(wakeWordEnabled = false) }
                    wakeWordEngine.stop()
                    stopForegroundAndSelf("Wake listener stopped")
                }
            }
            ACTION_TOGGLE_WAKE -> {
                serviceScope.launch {
                    val current = settingsRepository.settings.first()
                    settingsRepository.update { it.copy(wakeWordEnabled = !current.wakeWordEnabled) }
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
                    voiceController.interrupt()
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
                // Policy flow handles start/pause/stop automatically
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

        // Recover Sherpa capture loop if ended unexpectedly and renew bounded conversation wakelock.
        serviceScope.launch {
            while (isActive) {
                delay(1_000L)
                renewConversationWakeLockIfNeeded()
                wakePolicyMutex.withLock {
                    val settings = settingsRepository.settings.first()
                    if (wakeRuntimeRegistry.state.value.isWakeListening &&
                        !wakeWordEngine.diagnostics.value.isCapturing &&
                        shouldCaptureWakeNow(settings)
                    ) {
                        runCatching {
                            wakeWordEngine.startIfPermitted(
                                keyword = settings.wakePhrase,
                                sensitivity = settings.wakeSensitivity,
                                numThreads = wakeRuntimeRegistry.state.value.numThreads,
                                canStart = { shouldCaptureWakeNow(settings) }
                            )
                        }.onFailure { SafeLog.w(TAG, "Wake capture retry failed: ${it.message}") }
                    }
                }
            }
        }

        // Prewarm active language cache for fast wake-to-listening handover
        serviceScope.launch {
            val settings = settingsRepository.settings.first()
            liveAsrSession.prewarmLocale(settings.language.bcp47)
        }

        // Handle Sherpa wake detections -> stop wake engine immediately -> launch ASR turn
        serviceScope.launch {
            wakeWordEngine.detections.collect { event ->
                SafeLog.i(TAG, "Wake detection received in service: ${event.keyword}")
                wakeWordEngine.stop()
                wakeRuntimeRegistry.update {
                    it.copy(
                        isWakeListening = false,
                        isPausedForTurn = true,
                        lastWakeKeyword = event.keyword,
                        lastWakeAtMs = event.detectedAtElapsedMs,
                        statusMessage = "Wake detected — listening..."
                    )
                }
                auditLogger.log(
                    AuditEvent(
                        category = "VOICE",
                        action = "WAKE_DETECTED",
                        summary = "Wake word '${event.keyword}' detected",
                        riskLevel = RiskLevel.LOW,
                        outcome = "SUCCESS"
                    )
                )
                voiceController.startWakeTriggeredTurn(
                    detectedAtElapsedMs = event.detectedAtElapsedMs,
                    triggerSource = "WAKE_WORD"
                )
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
                // REST connections do not own the microphone while idle. Keeping one open
                // must not disable wake detection until the 90 second disconnect timer.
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
                selectHeadsetInput()
                val isBusy = sample.isConversationActive || sample.voiceState != VoiceState.IDLE ||
                    sample.holdsSessionMic ||
                    sample.isPushToTalkActive ||
                    sample.hasPendingConfirmation

                if (sample.isConversationActive) {
                    acquireOrRenewConversationWakeLock()
                } else {
                    releaseConversationWakeLock()
                }

                floatingStopOverlayManager.setVisible(
                    sample.isConversationActive || sample.voiceState != VoiceState.IDLE || sample.hasPendingConfirmation
                )

                val shouldCapture = wakePolicyMutex.withLock {
                    val freshUi = voiceController.uiState.value
                    val freshBusy = freshUi.isConversationActive || freshUi.voiceState != VoiceState.IDLE ||
                        (freshUi.isSessionActive && freshUi.activeProviderType?.isRestTextProvider != true) ||
                        freshUi.isPushToTalkActive ||
                        freshUi.pendingConfirmation != null
                    val freshInCall = audioModeFlow.value == AudioManager.MODE_IN_CALL ||
                        audioModeFlow.value == AudioManager.MODE_RINGTONE
                    val freshDecision = WakeBatteryPolicy.evaluate(
                        WakePolicyInput(
                            wakeWordEnabled = sample.settings.wakeWordEnabled,
                            hasMicPermission = hasRecordAudioPermission(),
                            batteryMode = sample.settings.batteryMode.toWakeMode(),
                            isScreenInteractive = screenInteractiveFlow.value,
                            isCharging = chargingFlow.value,
                            isBusyWithVoiceTurn = freshBusy,
                            isInTelephonyCall = freshInCall
                        )
                    )
                    if (freshDecision.shouldCaptureWakeAudio) {
                        wakeWordEngine.startIfPermitted(
                            keyword = sample.settings.wakePhrase,
                            sensitivity = sample.settings.wakeSensitivity,
                            numThreads = freshDecision.numThreads,
                            canStart = { shouldCaptureWakeNow(sample.settings) }
                        )
                    } else {
                        wakeWordEngine.stop()
                    }
                    freshDecision
                }

                if (isServiceDestroyed) return@collect

                val summaryText = when {
                    sample.voiceState == VoiceState.LISTENING -> "Listening..."
                    sample.voiceState == VoiceState.THINKING -> "Thinking..."
                    sample.voiceState == VoiceState.SPEAKING -> "Speaking..."
                    sample.voiceState == VoiceState.AWAITING_CONFIRMATION -> "Awaiting confirmation"
                    else -> shouldCapture.reason
                }

                wakeRuntimeRegistry.update {
                    it.copy(
                        isServiceRunning = true,
                        isWakeListening = shouldCapture.shouldCaptureWakeAudio,
                        isPausedForTurn = isBusy,
                        isScreenInteractive = screenInteractiveFlow.value,
                        isCharging = chargingFlow.value,
                        batteryModeName = sample.settings.batteryMode.name,
                        statusMessage = summaryText,
                        numThreads = shouldCapture.numThreads,
                        requiresUserResume = false,
                        resumeGuidance = null
                    )
                }

                updateNotification(summaryText, wakeListening = shouldCapture.shouldCaptureWakeAudio)
                FridayWidgetProvider.updateAllWidgets(
                    context = this@FridayAssistantService,
                    statusText = summaryText,
                    wakeActive = shouldCapture.shouldCaptureWakeAudio
                )
                FridayTileService.requestTileSync(this@FridayAssistantService)

                if (!shouldCapture.shouldRunService && !isBusy) {
                    stopForegroundAndSelf(shouldCapture.reason)
                }
            }
        }
    }

    private fun shouldCaptureWakeNow(settings: FridaySettings): Boolean {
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

    private fun selectHeadsetInput() {
        val audio = getSystemService(AudioManager::class.java)
        if (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_RINGTONE) return
        val headset = audio.availableCommunicationDevices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
        if (headset == null) {
            previousInputAudioMode?.let { previous ->
                runCatching { audio.clearCommunicationDevice(); audio.mode = previous }
            }
            previousInputAudioMode = null
            return
        }
        if (previousInputAudioMode == null) previousInputAudioMode = audio.mode
        if (audio.mode != AudioManager.MODE_IN_COMMUNICATION || audio.communicationDevice?.id != headset.id) {
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            val selected = audio.setCommunicationDevice(headset)
            SafeLog.i(TAG, "Bluetooth microphone routing requested: accepted=$selected")
        }
    }

    private fun ensureForegroundNotification(summary: String) {
        if (isForegrounded) return
        currentNotificationSummary = summary
        val notification = buildNotification(summary, wakeListening = false)
        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        )
        isForegrounded = true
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
