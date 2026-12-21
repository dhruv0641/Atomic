package com.friday.assistant.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Authoritative, thread-safe state machine for Friday's voice conversation lifecycle (§8.1).
 *
 * Guarantees:
 * - Every session & turn carries monotonic [sessionId] and [turnId] tokens.
 * - Late events from older sessions or turns are deterministically dropped and counted.
 * - Speech interruption transitions [VoiceStage.SPEAKING] -> [VoiceStage.INTERRUPTING] -> [VoiceStage.LISTENING]
 *   without cancelling unrelated non-barge-in-cancelable background tasks.
 */
class VoiceStateMachine(initialStage: VoiceStage = VoiceStage.STANDBY) {
    private val lock = Any()
    private val _snapshot = MutableStateFlow(VoiceEngineSnapshot(stage = initialStage))
    val snapshot: StateFlow<VoiceEngineSnapshot> = _snapshot.asStateFlow()

    val current: VoiceEngineSnapshot get() = _snapshot.value

    fun startNewSession(reason: String = "Session started"): Long = synchronized(lock) {
        val cur = _snapshot.value
        val nextSession = cur.sessionId + 1L
        _snapshot.value = cur.copy(
            sessionId = nextSession,
            lastTransitionReason = reason
        )
        nextSession
    }

    fun beginNewTurn(reason: String = "Turn started"): Pair<Long, Long> = synchronized(lock) {
        val cur = _snapshot.value
        val sessionId = if (cur.sessionId == 0L) 1L else cur.sessionId
        val nextTurn = cur.turnId + 1L
        _snapshot.value = cur.copy(
            sessionId = sessionId,
            turnId = nextTurn,
            lastTransitionReason = reason
        )
        sessionId to nextTurn
    }

    fun isCurrent(sessionId: Long? = null, turnId: Long? = null): Boolean = synchronized(lock) {
        val cur = _snapshot.value
        val sessionOk = sessionId == null || sessionId == cur.sessionId
        val turnOk = turnId == null || turnId == cur.turnId
        sessionOk && turnOk
    }

    /**
     * Attempts a transition to [target]. If [expectedSessionId] or [expectedTurnId] does not match
     * the authoritative current token, the event is dropped as stale and returns false.
     */
    fun transition(
        target: VoiceStage,
        expectedSessionId: Long? = null,
        expectedTurnId: Long? = null,
        reason: String = ""
    ): Boolean = synchronized(lock) {
        val cur = _snapshot.value
        if ((expectedSessionId != null && expectedSessionId != cur.sessionId) ||
            (expectedTurnId != null && expectedTurnId != cur.turnId)
        ) {
            _snapshot.value = cur.copy(staleEventsDropped = cur.staleEventsDropped + 1L)
            return false
        }
        if (cur.stage == target) {
            if (reason.isNotBlank()) {
                _snapshot.value = cur.copy(lastTransitionReason = reason)
            }
            return true
        }
        if (!isTransitionAllowed(cur.stage, target)) {
            _snapshot.value = cur.copy(
                invalidTransitionsRejected = cur.invalidTransitionsRejected + 1L
            )
            return false
        }
        _snapshot.value = cur.copy(
            stage = target,
            lastTransitionReason = reason.ifBlank { "${cur.stage.name} -> ${target.name}" }
        )
        return true
    }

    fun updateCaptureState(
        state: AudioCaptureState,
        expectedTurnId: Long? = null
    ): Boolean = synchronized(lock) {
        val cur = _snapshot.value
        if (expectedTurnId != null && expectedTurnId != cur.turnId) {
            _snapshot.value = cur.copy(staleEventsDropped = cur.staleEventsDropped + 1L)
            return false
        }
        _snapshot.value = cur.copy(captureState = state)
        return true
    }

    fun updatePlaybackState(
        state: PlaybackState,
        expectedSessionId: Long? = null
    ): Boolean = synchronized(lock) {
        val cur = _snapshot.value
        if (expectedSessionId != null && expectedSessionId != cur.sessionId) {
            _snapshot.value = cur.copy(staleEventsDropped = cur.staleEventsDropped + 1L)
            return false
        }
        _snapshot.value = cur.copy(playbackState = state)
        return true
    }

    fun registerBackgroundTask(task: ActiveTaskSummary) = synchronized(lock) {
        val cur = _snapshot.value
        val next = cur.activeBackgroundTasks.filterNot { it.taskId == task.taskId } + task
        _snapshot.value = cur.copy(activeBackgroundTasks = next)
    }

    fun completeBackgroundTask(taskId: String) = synchronized(lock) {
        val cur = _snapshot.value
        _snapshot.value = cur.copy(
            activeBackgroundTasks = cur.activeBackgroundTasks.filterNot { it.taskId == taskId }
        )
    }

    /**
     * Interrupts speech output while preserving unrelated authorized background tasks.
     */
    fun interruptSpeech(reason: String = "User barge-in"): List<ActiveTaskSummary> = synchronized(lock) {
        val cur = _snapshot.value
        val canceledTasks = cur.activeBackgroundTasks.filter { it.cancelableOnBargeIn }
        val keptTasks = cur.activeBackgroundTasks.filterNot { it.cancelableOnBargeIn }
        val nextStage = when (cur.stage) {
            VoiceStage.SPEAKING -> VoiceStage.INTERRUPTING
            VoiceStage.DISABLED -> VoiceStage.DISABLED
            else -> VoiceStage.LISTENING
        }
        _snapshot.value = cur.copy(
            stage = nextStage,
            playbackState = PlaybackState.FLUSHING,
            activeBackgroundTasks = keptTasks,
            lastTransitionReason = reason
        )
        canceledTasks
    }

    companion object {
        fun isTransitionAllowed(from: VoiceStage, to: VoiceStage): Boolean = when (from) {
            VoiceStage.DISABLED -> to in setOf(VoiceStage.STANDBY, VoiceStage.ACTIVATING, VoiceStage.RECOVERING)
            VoiceStage.STANDBY -> to in setOf(
                VoiceStage.DISABLED, VoiceStage.ACTIVATING, VoiceStage.LISTENING,
                VoiceStage.UNDERSTANDING, VoiceStage.RECOVERING
            )
            VoiceStage.ACTIVATING -> to in setOf(
                VoiceStage.LISTENING, VoiceStage.STANDBY, VoiceStage.RECOVERING, VoiceStage.DISABLED
            )
            VoiceStage.LISTENING -> to in setOf(
                VoiceStage.UNDERSTANDING, VoiceStage.STANDBY, VoiceStage.SPEAKING,
                VoiceStage.INTERRUPTING, VoiceStage.RECOVERING, VoiceStage.DISABLED
            )
            VoiceStage.UNDERSTANDING -> to in setOf(
                VoiceStage.EXECUTING, VoiceStage.CONFIRMING, VoiceStage.SPEAKING,
                VoiceStage.LISTENING, VoiceStage.STANDBY, VoiceStage.RECOVERING
            )
            VoiceStage.EXECUTING -> to in setOf(
                VoiceStage.CONFIRMING, VoiceStage.SPEAKING, VoiceStage.LISTENING,
                VoiceStage.STANDBY, VoiceStage.RECOVERING, VoiceStage.INTERRUPTING
            )
            VoiceStage.CONFIRMING -> to in setOf(
                VoiceStage.EXECUTING, VoiceStage.LISTENING, VoiceStage.SPEAKING,
                VoiceStage.STANDBY, VoiceStage.RECOVERING, VoiceStage.INTERRUPTING
            )
            VoiceStage.SPEAKING -> to in setOf(
                VoiceStage.INTERRUPTING, VoiceStage.LISTENING, VoiceStage.STANDBY,
                VoiceStage.CONFIRMING, VoiceStage.RECOVERING
            )
            VoiceStage.INTERRUPTING -> to in setOf(
                VoiceStage.LISTENING, VoiceStage.STANDBY, VoiceStage.UNDERSTANDING,
                VoiceStage.RECOVERING, VoiceStage.DISABLED
            )
            VoiceStage.RECOVERING -> to in setOf(
                VoiceStage.EXECUTING, VoiceStage.LISTENING, VoiceStage.STANDBY, VoiceStage.DISABLED
            )
        }
    }
}
