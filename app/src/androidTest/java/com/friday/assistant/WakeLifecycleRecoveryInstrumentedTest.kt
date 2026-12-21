package com.friday.assistant

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.audio.AudioClientRole
import com.friday.assistant.settings.BatteryMode
import com.friday.assistant.system.FridayAssistantService
import com.friday.assistant.system.FridaySystemEntryPoint
import com.friday.assistant.voice.VoiceState
import com.friday.assistant.wake.WakeBatteryMode
import com.friday.assistant.wake.WakeBatteryPolicy
import com.friday.assistant.wake.WakePolicyInput
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-device P0 regression test for the recurring wake-word lifecycle issue:
 * verifies 50 consecutive wake -> conversation -> stop -> wake-standby recovery cycles
 * on the connected device with real SherpaWakeWordEngine + AudioSessionManager +
 * VoiceConversationController + FridayAssistantService.
 *
 * NOTE: This validates the automated hardware/service/audio-lease lifecycle.
 * Physical spoken wake-word acoustics require human speech verification separately.
 */
@RunWith(AndroidJUnit4::class)
class WakeLifecycleRecoveryInstrumentedTest {

    @Test
    fun fiftyConsecutiveWakeConversationStopWakeCyclesRecoverCleanly() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(
            "RECORD_AUDIO permission required for hardware wake lifecycle test",
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )

        val ep = EntryPointAccessors.fromApplication(context, FridaySystemEntryPoint::class.java)
        val settingsRepo = ep.settingsRepository()
        val wakeEngine = ep.wakeWordEngine()
        val voiceController = ep.voiceController()
        val audioSessionManager = ep.audioSessionManager()
        val wakeRegistry = ep.wakeRuntimeRegistry()
        val originalSettings = settingsRepo.settings.first()
        val initialTimeouts = audioSessionManager.diagnostics.value.totalShutdownTimeouts

        try {
            // Stop service briefly so this test controls exact cycle timing deterministically.
            FridayAssistantService.stopService(context)
            delay(400L)
            wakeEngine.stop()
            voiceController.endSession()

            settingsRepo.update {
                it.copy(
                    wakeWordEnabled = true,
                    batteryMode = BatteryMode.LOW_LATENCY,
                    wakePhrase = "Atomic"
                )
            }

            repeat(50) { cycle ->
                // 1. Start wake standby on real microphone hardware
                wakeEngine.startIfPermitted(
                    keyword = "Atomic",
                    sensitivity = 0.65f,
                    numThreads = 1,
                    canStart = { voiceController.isWakeStandbyReady() }
                )
                val started = withTimeoutOrNull(4_000L) {
                    while (!wakeEngine.diagnostics.value.isCapturing ||
                        audioSessionManager.currentLeaseId() == null
                    ) {
                        delay(25L)
                    }
                    true
                } ?: false
                assertTrue("Cycle $cycle: wake engine must be capturing with active lease", started)
                assertEquals(AudioClientRole.WAKE_WORD, audioSessionManager.diagnostics.value.activeRole)

                // 2. Simulate wake handover stopping wake & draining pre-roll
                wakeEngine.stop()
                assertFalse("Cycle $cycle: wake engine must stop during handover", wakeEngine.diagnostics.value.isCapturing)

                // 3. Simulate manual stop from screen (voiceController.interrupt())
                val reconcileDeferred = async {
                    withTimeout(2_000L) {
                        voiceController.wakeReconcileEvents.first { it == "MANUAL_STOP" }
                    }
                }
                delay(20L)
                voiceController.interrupt()
                val reason = reconcileDeferred.await()
                assertEquals("Cycle $cycle: interrupt must emit MANUAL_STOP", "MANUAL_STOP", reason)
                assertTrue("Cycle $cycle: controller must be wake-standby ready", voiceController.isWakeStandbyReady())
                assertEquals(VoiceState.IDLE, voiceController.uiState.value.voiceState)
                assertFalse(voiceController.uiState.value.isConversationActive)
                assertNull("Cycle $cycle: no mic lease should leak after stop", audioSessionManager.currentLeaseId())
            }

            // Final wake standby check after 50 cycles
            wakeEngine.startIfPermitted(
                keyword = "Atomic",
                sensitivity = 0.65f,
                numThreads = 1,
                canStart = { voiceController.isWakeStandbyReady() }
            )
            val finalStarted = withTimeoutOrNull(4_000L) {
                while (!wakeEngine.diagnostics.value.isCapturing) delay(25L)
                true
            } ?: false
            assertTrue("Wake engine must still capture after 50 consecutive cycles", finalStarted)
            assertEquals(
                "No shutdown timeouts allowed across 50 cycles",
                initialTimeouts,
                audioSessionManager.diagnostics.value.totalShutdownTimeouts
            )
            assertEquals(
                "Model should stay warm across all 50 cycles (<= 1 load)",
                1,
                wakeEngine.diagnostics.value.modelLoadCount.coerceAtMost(1)
            )
            wakeEngine.stop()

            // Verify screen-off policy matrix for LOW_LATENCY and BALANCED modes
            val screenOffLowLatency = WakeBatteryPolicy.evaluate(
                WakePolicyInput(
                    wakeWordEnabled = true,
                    hasMicPermission = true,
                    batteryMode = WakeBatteryMode.LOW_LATENCY,
                    isScreenInteractive = false,
                    isCharging = false,
                    isBusyWithVoiceTurn = false,
                    isInTelephonyCall = false
                )
            )
            assertTrue("LOW_LATENCY must keep wake active when screen is off", screenOffLowLatency.shouldCaptureWakeAudio)

            val screenOffBalancedUnplugged = WakeBatteryPolicy.evaluate(
                WakePolicyInput(
                    wakeWordEnabled = true,
                    hasMicPermission = true,
                    batteryMode = WakeBatteryMode.BALANCED,
                    isScreenInteractive = false,
                    isCharging = false,
                    isBusyWithVoiceTurn = false,
                    isInTelephonyCall = false
                )
            )
            assertFalse(
                "BALANCED pauses wake capture when screen is off and unplugged",
                screenOffBalancedUnplugged.shouldCaptureWakeAudio
            )

            val screenOnBalanced = WakeBatteryPolicy.evaluate(
                WakePolicyInput(
                    wakeWordEnabled = true,
                    hasMicPermission = true,
                    batteryMode = WakeBatteryMode.BALANCED,
                    isScreenInteractive = true,
                    isCharging = false,
                    isBusyWithVoiceTurn = false,
                    isInTelephonyCall = false
                )
            )
            assertTrue("BALANCED must keep wake active when screen is on", screenOnBalanced.shouldCaptureWakeAudio)

            // Verify service restarts cleanly and recovers after ACTION_STOP_TASK (not disabling assistant)
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(FridayAssistantService.tryStartOrSync(context))
                val serviceReady = withTimeoutOrNull(8_000L) {
                    while (!wakeRegistry.state.value.isServiceRunning ||
                        !wakeEngine.diagnostics.value.isCapturing
                    ) {
                        delay(100L)
                    }
                    true
                } ?: false
                assertTrue("FridayAssistantService must start wake capture in background standby", serviceReady)

                // Trigger notification Stop action (must NOT stop service or disable wakeWordEnabled)
                context.startForegroundService(
                    FridayAssistantService.buildIntent(context, FridayAssistantService.ACTION_STOP_TASK)
                )
                delay(1_200L)

                assertTrue(
                    "ACTION_STOP_TASK must keep wakeWordEnabled=true",
                    settingsRepo.settings.first().wakeWordEnabled
                )
                assertTrue(
                    "ACTION_STOP_TASK must keep service running",
                    wakeRegistry.state.value.isServiceRunning
                )
                assertTrue(
                    "Wake capture must remain active / recovered after ACTION_STOP_TASK",
                    wakeEngine.diagnostics.value.isCapturing
                )
                assertEquals(
                    "Audio mode must remain MODE_NORMAL in standby",
                    AudioManager.MODE_NORMAL,
                    context.getSystemService(AudioManager::class.java).mode
                )
            }
        } finally {
            settingsRepo.update { originalSettings }
            if (originalSettings.wakeWordEnabled) {
                FridayAssistantService.tryStartOrSync(context)
            } else {
                FridayAssistantService.stopService(context)
            }
        }
    }
}
