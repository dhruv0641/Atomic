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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Phase4WakeSystemInstrumentedTest {

    private fun entryPoint(): FridaySystemEntryPoint {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        return EntryPointAccessors.fromApplication(appContext, FridaySystemEntryPoint::class.java)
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
}
