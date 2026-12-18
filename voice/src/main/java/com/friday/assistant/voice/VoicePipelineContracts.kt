package com.friday.assistant.voice

enum class RoutingPath {
    FAST_PATH,
    CLOUD_PATH
}

/**
 * UI-facing 6-state projection kept for compatibility with existing views, tiles, and tests.
 * Derived directly from [VoiceStage] via [VoiceStateMachine].
 */
enum class VoiceState {
    IDLE,
    WAKE_LISTENING,
    LISTENING,
    THINKING,
    SPEAKING,
    AWAITING_CONFIRMATION
}

/**
 * Authoritative conversation engine state machine stages per MASTER_IMPLEMENTATION §8.1.
 */
enum class VoiceStage {
    DISABLED,
    STANDBY,
    ACTIVATING,
    LISTENING,
    UNDERSTANDING,
    EXECUTING,
    CONFIRMING,
    SPEAKING,
    INTERRUPTING,
    RECOVERING;

    fun toLegacyVoiceState(wakeCapturing: Boolean = false): VoiceState = when (this) {
        DISABLED, STANDBY -> if (wakeCapturing) VoiceState.WAKE_LISTENING else VoiceState.IDLE
        ACTIVATING, LISTENING -> VoiceState.LISTENING
        UNDERSTANDING, EXECUTING, RECOVERING -> VoiceState.THINKING
        CONFIRMING -> VoiceState.AWAITING_CONFIRMATION
        SPEAKING, INTERRUPTING -> VoiceState.SPEAKING
    }
}

enum class AudioCaptureState {
    IDLE,
    WAKE_STANDBY,
    PRE_ROLL_PRIMED,
    STREAMING_ASR,
    STREAMING_LIVE,
    SUSPENDED_TELEPHONY,
    SILENCED_BY_POLICY,
    RECOVERING
}

enum class PlaybackState {
    IDLE,
    BUFFERING,
    PLAYING_PCM,
    PLAYING_TTS,
    FLUSHING
}

data class ActiveTaskSummary(
    val turnId: Long,
    val taskId: String,
    val label: String,
    val cancelableOnBargeIn: Boolean = false
)

data class VoiceEngineSnapshot(
    val stage: VoiceStage = VoiceStage.STANDBY,
    val sessionId: Long = 0L,
    val turnId: Long = 0L,
    val captureState: AudioCaptureState = AudioCaptureState.IDLE,
    val playbackState: PlaybackState = PlaybackState.IDLE,
    val activeBackgroundTasks: List<ActiveTaskSummary> = emptyList(),
    val staleEventsDropped: Long = 0L,
    val invalidTransitionsRejected: Long = 0L,
    val lastTransitionReason: String = "Initialized"
)
