package com.friday.assistant.wake

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

data class WakeRuntimeSnapshot(
    val isServiceRunning: Boolean = false,
    val isWakeListening: Boolean = false,
    val isPausedForTurn: Boolean = false,
    val isScreenInteractive: Boolean = true,
    val isCharging: Boolean = false,
    val batteryModeName: String = "BALANCED",
    val statusMessage: String = "Wake listener inactive",
    val lastWakeKeyword: String? = null,
    val lastWakeAtMs: Long? = null,
    val numThreads: Int = 1,
    val requiresUserResume: Boolean = false,
    val resumeGuidance: String? = null
)

@Singleton
class WakeRuntimeRegistry @Inject constructor() {
    private val _state = MutableStateFlow(WakeRuntimeSnapshot())
    val state: StateFlow<WakeRuntimeSnapshot> = _state.asStateFlow()

    fun update(transform: (WakeRuntimeSnapshot) -> WakeRuntimeSnapshot) {
        _state.update(transform)
    }
}
