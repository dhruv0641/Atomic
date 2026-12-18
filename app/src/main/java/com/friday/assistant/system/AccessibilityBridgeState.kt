package com.friday.assistant.system

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

data class AccessibilityBridgeSnapshot(
    val isServiceBound: Boolean = false,
    val isEnabledInSettings: Boolean = false,
    val wasInterrupted: Boolean = false,
    val lastConnectedAtMs: Long? = null,
    val lastDisconnectedAtMs: Long? = null
) {
    val needsRebindOrReauth: Boolean
        get() = !isServiceBound && isEnabledInSettings

    val needsSettingsAuthorization: Boolean
        get() = !isEnabledInSettings
}

@Singleton
class AccessibilityBridgeState @Inject constructor() {
    private val _state = MutableStateFlow(AccessibilityBridgeSnapshot())
    val state: StateFlow<AccessibilityBridgeSnapshot> = _state.asStateFlow()

    fun onConnected(nowMs: Long = System.currentTimeMillis()) {
        _state.update {
            it.copy(
                isServiceBound = true,
                isEnabledInSettings = true,
                wasInterrupted = false,
                lastConnectedAtMs = nowMs
            )
        }
    }

    fun onInterrupted() {
        _state.update { it.copy(wasInterrupted = true) }
    }

    fun onDisconnected(nowMs: Long = System.currentTimeMillis()) {
        _state.update {
            it.copy(
                isServiceBound = false,
                lastDisconnectedAtMs = nowMs
            )
        }
    }

    fun syncSettingsStatus(enabledInSettings: Boolean) {
        _state.update { it.copy(isEnabledInSettings = enabledInSettings) }
    }
}
