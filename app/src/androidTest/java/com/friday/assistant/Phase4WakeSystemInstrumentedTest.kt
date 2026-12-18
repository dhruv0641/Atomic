package com.friday.assistant

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.service.quicksettings.TileService
import android.service.voice.VoiceInteractionService
import android.speech.RecognitionService
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.metrics.LatencyStage
import com.friday.assistant.core.metrics.LatencyTracker
import com.friday.assistant.settings.BatteryMode
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.system.FridayAssistantService
import com.friday.assistant.system.FridayRecognitionService
import com.friday.assistant.system.FridaySystemEntryPoint
import com.friday.assistant.system.FridayTileService
import com.friday.assistant.system.FridayVoiceInteractionService
import com.friday.assistant.system.FridayVoiceInteractionSessionService
import com.friday.assistant.system.FridayWidgetProvider
import com.friday.assistant.voice.VoiceState
import com.friday.assistant.wake.PcmAudioMath
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Phase4WakeSystemInstrumentedTest {

    private var savedSettings: com.friday.assistant.settings.FridaySettings? = null

    private fun entryPoint(): FridaySystemEntryPoint {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        return EntryPointAccessors.fromApplication(appContext, FridaySystemEntryPoint::class.java)
    }

    @Before
    fun isolateBeforeTest(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ep = entryPoint()
        savedSettings = ep.settingsRepository().settings.first()
        ep.settingsRepository().update { it.copy(wakeWordEnabled = false) }
        ep.voiceController().interrupt()
        ep.voiceController().endSession()
        ep.wakeWordEngine().stop()
        FridayAssistantService.stopService(context)
        ep.audioSessionManager().revokeCurrent()
        withTimeout(3_000L) {
            while (ep.wakeWordEngine().diagnostics.value.isCapturing ||
                ep.wakeRuntimeRegistry().state.value.isServiceRunning
            ) {
                delay(25L)
            }
        }
    }

    @After
    fun restoreAfterTest(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ep = entryPoint()
        ep.voiceController().interrupt()
        ep.voiceController().endSession()
        ep.wakeWordEngine().stop()
        FridayAssistantService.stopService(context)
        ep.audioSessionManager().revokeCurrent()
        withTimeout(3_000L) {
            while (ep.wakeWordEngine().diagnostics.value.isCapturing ||
                ep.wakeRuntimeRegistry().state.value.isServiceRunning
            ) {
                delay(25L)
            }
        }
        savedSettings?.let { orig ->
            ep.settingsRepository().update { orig }
        }
    }

    @Test
    fun manifestDeclaresTileWidgetVoiceInteractionAndRecognitionServices() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = context.packageManager

        val tileMatches = pm.queryIntentServices(
            Intent(TileService.ACTION_QS_TILE).setPackage(context.packageName),
            PackageManager.MATCH_DISABLED_COMPONENTS
        )
        assertTrue(
            "FridayTileService must resolve for QS_TILE",
            tileMatches.any { it.serviceInfo.name == FridayTileService::class.java.name }
        )

        val visMatches = pm.queryIntentServices(
            Intent(VoiceInteractionService.SERVICE_INTERFACE).setPackage(context.packageName),
            PackageManager.MATCH_DISABLED_COMPONENTS
        )
        assertTrue(
            "FridayVoiceInteractionService must resolve for VoiceInteractionService",
            visMatches.any { it.serviceInfo.name == FridayVoiceInteractionService::class.java.name }
        )

        val visSessionInfo = pm.getServiceInfo(
            ComponentName(context, FridayVoiceInteractionSessionService::class.java),
            0
        )
        assertEquals(
            "SessionService must run in main app process so Hilt state is shared",
            context.applicationInfo.processName,
            visSessionInfo.processName
        )

        val recogMatches = pm.queryIntentServices(
            Intent(RecognitionService.SERVICE_INTERFACE).setPackage(context.packageName),
            PackageManager.MATCH_DISABLED_COMPONENTS
        )
        assertTrue(
            "FridayRecognitionService must resolve for RecognitionService",
            recogMatches.any { it.serviceInfo.name == FridayRecognitionService::class.java.name }
        )

        val widgetViews = FridayWidgetProvider.buildRemoteViews(
            context = context,
            statusText = "Ready • Tap Talk",
            wakeActive = true
        )
        assertNotNull(widgetViews)
        assertEquals(R.layout.widget_friday, widgetViews.layoutId)
    }

    @Test
    fun wakeFgsStartsCapturesBenchmarkHandoverAndRespectsBatteryModesAndStop() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        assumeTrue("RECORD_AUDIO must be granted on device to test wake FGS", hasMic)

        val ep = entryPoint()
        val settingsRepo = ep.settingsRepository()
        val wakeRegistry = ep.wakeRuntimeRegistry()
        val wakeEngine = ep.wakeWordEngine()
        val voiceController = ep.voiceController()
        val originalSettings = settingsRepo.settings.first()

        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                withTimeout(45_000L) {
                    ep.liveAsrSession().prewarmLocale("en-IN")

                    settingsRepo.update {
                        it.copy(
                            wakeWordEnabled = true,
                            wakePhrase = "Hey Friday",
                            batteryMode = BatteryMode.LOW_LATENCY
                        )
                    }
                    FridayAssistantService.startOrSync(context)

                    // Wait for FGS microphone service + sherpa capture loop
                    while (!wakeRegistry.state.value.isWakeListening ||
                        wakeEngine.diagnostics.value.framesProcessed < 20L
                    ) {
                        delay(50L)
                    }

                    val diag = wakeEngine.diagnostics.value
                    assertTrue(wakeRegistry.state.value.isServiceRunning)
                    assertEquals(1, diag.numThreads)
                    assertFalse("AudioRecord should not be silenced", diag.isClientSilenced)

                    // Benchmark WAKE_TO_LISTENING handover x3 (prewarmed locale)
                    val handoverLatenciesMs = mutableListOf<Long>()
                    repeat(3) { idx ->
                        voiceController.startWakeTriggeredTurn(triggerSource = "BENCH_$idx")
                        while (voiceController.uiState.value.lastWakeToListeningMs == null &&
                            voiceController.uiState.value.errorBanner == null
                        ) {
                            delay(25L)
                        }
                        val ms = voiceController.uiState.value.lastWakeToListeningMs
                        if (ms != null) {
                            handoverLatenciesMs += ms
                        }
                        // Stop active turn via FGS ACTION_STOP_TASK
                        context.startService(
                            FridayAssistantService.buildIntent(
                                context,
                                FridayAssistantService.ACTION_STOP_TASK
                            )
                        )
                        while (voiceController.uiState.value.voiceState != VoiceState.IDLE) {
                            delay(30L)
                        }
                        delay(150L)
                    }
                    assertTrue(
                        "Expected wake-to-listening handover measurement",
                        handoverLatenciesMs.isNotEmpty()
                    )
                    val p50 = PcmAudioMath.percentile(handoverLatenciesMs, 0.50)
                    val p95 = PcmAudioMath.percentile(handoverLatenciesMs, 0.95)
                    android.util.Log.i(
                        "Phase4Bench",
                        "WAKE_TO_LISTENING samples=$handoverLatenciesMs p50=${p50}ms p95=${p95}ms " +
                            "tracker=${ep.latencyTracker().summary(LatencyStage.WAKE_TO_LISTENING)}"
                    )
                    assertTrue("Handover p95=${p95}ms should be < 2000ms", p95 < 2000L)

                    // Battery Saver stops wake FGS
                    settingsRepo.update { it.copy(batteryMode = BatteryMode.BATTERY_SAVER) }
                    while (wakeRegistry.state.value.isServiceRunning ||
                        wakeEngine.diagnostics.value.isCapturing
                    ) {
                        delay(40L)
                    }
                    assertFalse(wakeRegistry.state.value.isServiceRunning)
                    assertFalse(wakeEngine.diagnostics.value.isCapturing)
                }
            } finally {
                voiceController.interrupt()
                settingsRepo.update { originalSettings }
                FridayAssistantService.stopService(context)
            }
        }
    }

    @Test
    fun wakeCaptureContinuesWhenActivityIsBackgrounded() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ep = entryPoint()
        val settingsRepo = ep.settingsRepository()
        val original = settingsRepo.settings.first()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                settingsRepo.update {
                    it.copy(
                        wakeWordEnabled = true,
                        wakePhrase = "Hey Friday",
                        batteryMode = BatteryMode.LOW_LATENCY
                    )
                }
                FridayAssistantService.startOrSync(context)
                withTimeout(20_000L) {
                    while (ep.wakeWordEngine().diagnostics.value.framesProcessed < 20L) delay(50)
                }
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                val before = ep.wakeWordEngine().diagnostics.value.framesProcessed
                delay(3_000L)
                val after = ep.wakeWordEngine().diagnostics.value
                assertTrue("Wake frames must advance while app is backgrounded", after.framesProcessed > before + 20)
                assertTrue("Capture must remain active", after.isCapturing)
                assertFalse("Background capture must not be silenced", after.isClientSilenced)
                assertTrue(ep.wakeRuntimeRegistry().state.value.isServiceRunning)
                assertTrue(ep.wakeRuntimeRegistry().state.value.isWakeListening)

                val modelLoads = after.modelLoadCount
                repeat(3) { turn ->
                    ep.voiceController().startWakeTriggeredTurn(triggerSource = "REPEAT_$turn")
                    assertTrue(ep.voiceController().uiState.value.isPushToTalkActive)
                    ep.voiceController().interrupt()
                    ep.voiceController().sendTextPrompt("turn off the flashlight")
                    val rearmStartedAt = android.os.SystemClock.elapsedRealtime()
                    withTimeout(6_000L) {
                        while (ep.voiceController().uiState.value.voiceState != VoiceState.IDLE ||
                            !ep.wakeWordEngine().diagnostics.value.isCapturing ||
                            ep.wakeWordEngine().diagnostics.value.framesProcessed < 10L
                        ) delay(25)
                    }
                    val rearmMs = android.os.SystemClock.elapsedRealtime() - rearmStartedAt
                    android.util.Log.i("WakeRepeatTest", "turn=$turn rearmMs=$rearmMs")
                    assertEquals("Repeated commands must reuse the wake model",
                        modelLoads, ep.wakeWordEngine().diagnostics.value.modelLoadCount)
                    assertFalse(ep.wakeWordEngine().diagnostics.value.isClientSilenced)
                }

                // Simulate unexpected capture termination while policy still requests listening.
                ep.wakeWordEngine().stop()
                withTimeout(6_000L) {
                    while (!ep.wakeWordEngine().diagnostics.value.isCapturing ||
                        ep.wakeWordEngine().diagnostics.value.framesProcessed < 10L
                    ) delay(25)
                }
                assertEquals(modelLoads, ep.wakeWordEngine().diagnostics.value.modelLoadCount)
            } finally {
                settingsRepo.update { original }
                FridayAssistantService.stopService(context)
            }
        }
    }

    @Test
    fun atomicStandbyYieldsMicrophoneToConversationAndRestartsAfterEnd() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ep = entryPoint()
        val controller = ep.voiceController()
        val original = ep.settingsRepository().settings.first()
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                ep.settingsRepository().update {
                    it.copy(wakeWordEnabled = true, wakePhrase = "Atomic", batteryMode = BatteryMode.LOW_LATENCY)
                }
                FridayAssistantService.startOrSync(context)
                withTimeout(15_000L) {
                    while (!ep.wakeRuntimeRegistry().state.value.isWakeListening ||
                        !ep.wakeWordEngine().diagnostics.value.isCapturing ||
                        ep.wakeWordEngine().diagnostics.value.framesProcessed < 10L
                    ) {
                        delay(25)
                    }
                }
                // Standby wake must run on Sherpa KWS, never continuous SpeechRecognizer.
                assertFalse("Atomic standby must not hold SpeechRecognizer open", ep.liveAsrSession().isRecognizing)
                controller.startWakeTriggeredTurn(triggerSource = "ATOMIC_HANDOVER_TEST")
                withTimeout(6_000L) {
                    controller.uiState.first { it.lastWakeToListeningMs != null }
                }
                assertTrue(controller.uiState.value.isConversationActive)
                assertFalse(
                    "Sherpa wake capture must yield microphone during active conversation",
                    ep.wakeWordEngine().diagnostics.value.isCapturing
                )
                controller.sendTextPrompt("end conversation")
                withTimeout(8_000L) {
                    while (controller.uiState.value.isConversationActive ||
                        !ep.wakeRuntimeRegistry().state.value.isWakeListening ||
                        !ep.wakeWordEngine().diagnostics.value.isCapturing
                    ) {
                        delay(25)
                    }
                }
                assertFalse(controller.uiState.value.isPushToTalkActive)
                assertEquals(VoiceState.IDLE, controller.uiState.value.voiceState)
            } finally {
                controller.interrupt()
                controller.endSession()
                ep.settingsRepository().update { original }
                FridayAssistantService.stopService(context)
            }
        }
    }

    @Test
    fun conversationKeepsListeningAcrossSilentTurnsUntilExplicitEnd() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ep = entryPoint()
        val controller = ep.voiceController()
        val original = ep.settingsRepository().settings.first()
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                ep.settingsRepository().update {
                    it.copy(wakeWordEnabled = true, batteryMode = BatteryMode.LOW_LATENCY)
                }
                FridayAssistantService.startOrSync(context)
                controller.startWakeTriggeredTurn(triggerSource = "CONTINUOUS_TEST")
                withTimeout(10_000L) {
                    controller.uiState.first { it.lastWakeToListeningMs != null }
                }
                assertTrue(controller.uiState.value.isConversationActive)
                repeat(2) {
                    val returnedIdle = async(start = CoroutineStart.UNDISPATCHED) {
                        controller.uiState.first { it.voiceState == VoiceState.IDLE }
                    }
                    controller.stopPushToTalk(explicitTapDone = false)
                    withTimeout(6_000L) { returnedIdle.await() }
                    withTimeout(6_000L) {
                        controller.uiState.first { it.voiceState == VoiceState.LISTENING && it.isPushToTalkActive }
                    }
                    assertTrue("Silence must not end the conversation", controller.uiState.value.isConversationActive)
                    assertFalse("Wake detector must remain paused during the conversation",
                        ep.wakeWordEngine().diagnostics.value.isCapturing)
                }
                controller.sendTextPrompt("end conversation")
                delay(700L)
                assertFalse(controller.uiState.value.isConversationActive)
                assertFalse(controller.uiState.value.isPushToTalkActive)
                assertEquals(VoiceState.IDLE, controller.uiState.value.voiceState)
            } finally {
                controller.interrupt()
                ep.settingsRepository().update { original }
                FridayAssistantService.stopService(context)
            }
        }
    }

    @Test
    fun spokenStopPhraseCancelsPendingActionAndLogsAuditEvent() = runBlocking {
        val ep = entryPoint()
        val voiceController = ep.voiceController()
        val auditLogger = ep.auditLogger()

        ActivityScenario.launch(MainActivity::class.java).use {
            withTimeout(20_000L) {
                // Enter AWAITING_CONFIRMATION via fast-path high-risk tool
                voiceController.sendTextPrompt("call +919999999999")
                while (voiceController.uiState.value.pendingConfirmation == null) {
                    delay(30L)
                }
                assertEquals(VoiceState.AWAITING_CONFIRMATION, voiceController.uiState.value.voiceState)

                // Issue spoken stop command
                voiceController.sendTextPrompt("ruko")
                while (voiceController.uiState.value.voiceState != VoiceState.IDLE ||
                    voiceController.uiState.value.pendingConfirmation != null
                ) {
                    delay(30L)
                }
                assertEquals(VoiceState.IDLE, voiceController.uiState.value.voiceState)

                val recent = auditLogger.observeRecent(10).first()
                assertTrue(
                    "SPOKEN_STOP audit event expected",
                    recent.any { it.category == "VOICE" && it.action == "SPOKEN_STOP" }
                )
            }
        }
    }

    @Test
    fun fiftyConsecutiveWakeAndConversationHandoversNeverDeadlockOrLeak(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        assumeTrue("RECORD_AUDIO must be granted on device", hasMic)

        val ep = entryPoint()
        val settingsRepo = ep.settingsRepository()
        val wakeEngine = ep.wakeWordEngine()
        val controller = ep.voiceController()
        val audioManager = context.getSystemService(android.media.AudioManager::class.java)
        val modeBefore = audioManager.mode

        ActivityScenario.launch(MainActivity::class.java).use {
            withTimeout(90_000L) {
                settingsRepo.update {
                    it.copy(
                        wakeWordEnabled = true,
                        wakePhrase = "Hey Friday",
                        batteryMode = BatteryMode.LOW_LATENCY
                    )
                }
                FridayAssistantService.startOrSync(context)

                while (!wakeEngine.diagnostics.value.isCapturing ||
                    wakeEngine.diagnostics.value.framesProcessed < 10L
                ) {
                    delay(25L)
                }
                val baselineModelLoads = wakeEngine.diagnostics.value.modelLoadCount
                val handoverLatencies = mutableListOf<Long>()

                repeat(50) { cycle ->
                    controller.startWakeTriggeredTurn(triggerSource = "STRESS_$cycle")
                    while (controller.uiState.value.lastWakeToListeningMs == null &&
                        controller.uiState.value.voiceState != VoiceState.LISTENING
                    ) {
                        delay(15L)
                    }
                    controller.uiState.value.lastWakeToListeningMs?.let { handoverLatencies += it }
                    assertFalse(
                        "Wake capture must yield mic on cycle=$cycle",
                        wakeEngine.diagnostics.value.isCapturing
                    )

                    if (cycle % 2 == 0) {
                        controller.interrupt()
                    } else {
                        controller.endSession()
                    }

                    while (controller.uiState.value.isConversationActive ||
                        controller.uiState.value.voiceState != VoiceState.IDLE ||
                        !wakeEngine.diagnostics.value.isCapturing
                    ) {
                        delay(20L)
                    }
                }

                assertEquals(
                    "Wake model must stay warm without reloading across 50 handovers",
                    baselineModelLoads,
                    wakeEngine.diagnostics.value.modelLoadCount
                )
                assertFalse("Mic should not be silenced after 50 cycles", wakeEngine.diagnostics.value.isClientSilenced)

                settingsRepo.update { it.copy(wakeWordEnabled = false) }
                FridayAssistantService.stopService(context)
                wakeEngine.stop()
                while (wakeEngine.diagnostics.value.isCapturing ||
                    ep.wakeRuntimeRegistry().state.value.isServiceRunning
                ) {
                    delay(25L)
                }

                val sessionSnapshot = ep.audioSessionManager().diagnostics.value
                org.junit.Assert.assertNull("No active lease should leak after shutdown", sessionSnapshot.activeSessionId)
                assertEquals("AudioManager mode must return cleanly", modeBefore, audioManager.mode)
                android.util.Log.i(
                    "Phase4Stress50",
                    "50 handovers passed: p50=${PcmAudioMath.percentile(handoverLatencies, 0.50)}ms " +
                        "p95=${PcmAudioMath.percentile(handoverLatencies, 0.95)}ms " +
                        "deadObject=${sessionSnapshot.totalDeadObjectRecoveries} " +
                        "staleDropped=${sessionSnapshot.staleCallbacksDropped}"
                )
            }
        }
    }
}
