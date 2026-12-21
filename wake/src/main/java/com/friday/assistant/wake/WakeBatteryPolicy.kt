package com.friday.assistant.wake

enum class WakeBatteryMode {
    BALANCED,
    LOW_LATENCY,
    BATTERY_SAVER
}

data class WakePolicyInput(
    val wakeWordEnabled: Boolean,
    val hasMicPermission: Boolean,
    val batteryMode: WakeBatteryMode,
    val isScreenInteractive: Boolean,
    val isCharging: Boolean,
    val isBusyWithVoiceTurn: Boolean,
    val isInTelephonyCall: Boolean
)

data class WakePolicyDecision(
    val shouldRunService: Boolean,
    val shouldCaptureWakeAudio: Boolean,
    val numThreads: Int,
    val reason: String
)

object WakeBatteryPolicy {
    fun evaluate(input: WakePolicyInput): WakePolicyDecision {
        if (!input.wakeWordEnabled || !input.hasMicPermission) {
            return WakePolicyDecision(
                shouldRunService = false,
                shouldCaptureWakeAudio = false,
                numThreads = 1,
                reason = if (!input.hasMicPermission) "Microphone permission missing" else "Wake word disabled"
            )
        }
        if (input.batteryMode == WakeBatteryMode.BATTERY_SAVER) {
            return WakePolicyDecision(
                shouldRunService = false,
                shouldCaptureWakeAudio = false,
                numThreads = 1,
                reason = "Battery Saver: PTT, tile, widget & Assistant only"
            )
        }
        if (input.isInTelephonyCall) {
            return WakePolicyDecision(
                shouldRunService = true,
                shouldCaptureWakeAudio = false,
                numThreads = 1,
                reason = "Paused during phone call"
            )
        }
        if (input.isBusyWithVoiceTurn) {
            return WakePolicyDecision(
                shouldRunService = true,
                shouldCaptureWakeAudio = false,
                numThreads = 1,
                reason = "Paused for active conversation"
            )
        }
        return when (input.batteryMode) {
            WakeBatteryMode.LOW_LATENCY -> WakePolicyDecision(
                shouldRunService = true,
                shouldCaptureWakeAudio = true,
                numThreads = 2,
                reason = "Listening (screen-on & screen-off)"
            )
            WakeBatteryMode.BALANCED -> {
                val activeWindow = input.isScreenInteractive || input.isCharging
                WakePolicyDecision(
                    shouldRunService = true,
                    shouldCaptureWakeAudio = activeWindow,
                    numThreads = 1,
                    reason = if (activeWindow) {
                        if (input.isCharging && !input.isScreenInteractive) "Listening (charging)"
                        else "Listening (screen on)"
                    } else {
                        "Paused (screen off • Balanced)"
                    }
                )
            }
            WakeBatteryMode.BATTERY_SAVER -> WakePolicyDecision(
                shouldRunService = false,
                shouldCaptureWakeAudio = false,
                numThreads = 1,
                reason = "Battery Saver"
            )
        }
    }
}
