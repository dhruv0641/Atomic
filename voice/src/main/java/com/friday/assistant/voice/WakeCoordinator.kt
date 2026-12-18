package com.friday.assistant.voice

import com.friday.assistant.wake.SherpaWakeWordEngine
import com.friday.assistant.wake.WakeCaptureDiagnostics
import com.friday.assistant.wake.WakeWordEngine

/**
 * Coordinates wake-word engine lifecycle during wake -> active turn handovers,
 * preserving the 300–750 ms pre-roll PCM buffer so initial post-wake speech is never clipped (§8.4 / P2-4).
 */
class WakeCoordinator(
    private val wakeWordEngine: WakeWordEngine,
    private val stateMachine: VoiceStateMachine
) {
    suspend fun stopAndDrainPreRoll(
        maxSamples: Int = DEFAULT_PREROLL_SAMPLES
    ): ShortArray {
        stateMachine.updateCaptureState(AudioCaptureState.PRE_ROLL_PRIMED)
        runCatching { wakeWordEngine.stop() }
        return runCatching { wakeWordEngine.drainPreRollPcm16(maxSamples) }
            .getOrDefault(ShortArray(0))
    }

    suspend fun stopSilently() {
        runCatching { wakeWordEngine.stop() }
    }

    fun diagnostics(): WakeCaptureDiagnostics? =
        (wakeWordEngine as? SherpaWakeWordEngine)?.diagnostics?.value

    companion object {
        const val DEFAULT_PREROLL_SAMPLES = 7_200 // 450 ms @ 16 kHz (clamped 300..750 ms)
    }
}
