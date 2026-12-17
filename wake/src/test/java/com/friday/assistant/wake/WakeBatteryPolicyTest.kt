package com.friday.assistant.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeBatteryPolicyTest {

    @Test
    fun disabledWakeStopsServiceAndCapture() {
        val decision = WakeBatteryPolicy.evaluate(
            WakePolicyInput(
                wakeWordEnabled = false,
                hasMicPermission = true,
                batteryMode = WakeBatteryMode.LOW_LATENCY,
                isScreenInteractive = true,
                isCharging = true,
                isBusyWithVoiceTurn = false,
                isInTelephonyCall = false
            )
        )
        assertFalse(decision.shouldRunService)
        assertFalse(decision.shouldCaptureWakeAudio)
    }

    @Test
    fun missingMicStopsServiceAndCapture() {
        val decision = WakeBatteryPolicy.evaluate(
            WakePolicyInput(
                wakeWordEnabled = true,
                hasMicPermission = false,
                batteryMode = WakeBatteryMode.LOW_LATENCY,
                isScreenInteractive = true,
                isCharging = false,
                isBusyWithVoiceTurn = false,
                isInTelephonyCall = false
            )
        )
        assertFalse(decision.shouldRunService)
        assertFalse(decision.shouldCaptureWakeAudio)
    }

    @Test
    fun batterySaverNeverRunsWakeService() {
        val decision = WakeBatteryPolicy.evaluate(
            WakePolicyInput(
                wakeWordEnabled = true,
                hasMicPermission = true,
                batteryMode = WakeBatteryMode.BATTERY_SAVER,
                isScreenInteractive = true,
                isCharging = true,
                isBusyWithVoiceTurn = false,
                isInTelephonyCall = false
            )
        )
        assertFalse(decision.shouldRunService)
        assertFalse(decision.shouldCaptureWakeAudio)
    }

    @Test
    fun balancedCapturesWhileScreenOnOrChargingAndPausesScreenOffOnBattery() {
        val screenOn = WakeBatteryPolicy.evaluate(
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
        assertTrue(screenOn.shouldRunService)
        assertTrue(screenOn.shouldCaptureWakeAudio)
        assertEquals(1, screenOn.numThreads)

        val screenOffBattery = WakeBatteryPolicy.evaluate(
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
        assertTrue(screenOffBattery.shouldRunService)
        assertFalse(screenOffBattery.shouldCaptureWakeAudio)

        val screenOffCharging = screenOffBattery.let {
            WakeBatteryPolicy.evaluate(
                WakePolicyInput(
                    wakeWordEnabled = true,
                    hasMicPermission = true,
                    batteryMode = WakeBatteryMode.BALANCED,
                    isScreenInteractive = false,
                    isCharging = true,
                    isBusyWithVoiceTurn = false,
                    isInTelephonyCall = false
                )
            )
        }
        assertTrue(screenOffCharging.shouldRunService)
        assertTrue(screenOffCharging.shouldCaptureWakeAudio)
    }

    @Test
    fun lowLatencyCapturesEvenScreenOffOnBatteryWithSingleThread() {
        val decision = WakeBatteryPolicy.evaluate(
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
        assertTrue(decision.shouldRunService)
        assertTrue(decision.shouldCaptureWakeAudio)
        assertEquals(1, decision.numThreads)
    }

    @Test
    fun activeVoiceTurnAndTelephonyCallPauseWakeCapture() {
        val busy = WakeBatteryPolicy.evaluate(
            WakePolicyInput(
                wakeWordEnabled = true,
                hasMicPermission = true,
                batteryMode = WakeBatteryMode.LOW_LATENCY,
                isScreenInteractive = true,
                isCharging = false,
                isBusyWithVoiceTurn = true,
                isInTelephonyCall = false
            )
        )
        assertTrue(busy.shouldRunService)
        assertFalse(busy.shouldCaptureWakeAudio)

        val inCall = WakeBatteryPolicy.evaluate(
            WakePolicyInput(
                wakeWordEnabled = true,
                hasMicPermission = true,
                batteryMode = WakeBatteryMode.LOW_LATENCY,
                isScreenInteractive = true,
                isCharging = false,
                isBusyWithVoiceTurn = false,
                isInTelephonyCall = true
            )
        )
        assertTrue(inCall.shouldRunService)
        assertFalse(inCall.shouldCaptureWakeAudio)
    }
}
