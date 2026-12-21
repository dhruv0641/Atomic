package com.friday.assistant.system

import com.friday.assistant.automation.NotificationStore
import com.friday.assistant.automation.ScreenAutomationEngine
import com.friday.assistant.core.audio.AudioSessionManager
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.metrics.LatencyTracker
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.tools.CapabilityRegistry
import com.friday.assistant.tools.ToolRegistry
import com.friday.assistant.voice.LiveAsrSession
import com.friday.assistant.voice.VoiceConversationController
import com.friday.assistant.wake.SherpaWakeWordEngine
import com.friday.assistant.wake.WakeRuntimeRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface FridaySystemEntryPoint {
    fun settingsRepository(): SettingsRepository
    fun wakeRuntimeRegistry(): WakeRuntimeRegistry
    fun wakeWordEngine(): SherpaWakeWordEngine
    fun voiceController(): VoiceConversationController
    fun liveAsrSession(): LiveAsrSession
    fun latencyTracker(): LatencyTracker
    fun auditLogger(): AuditLogger
    fun notificationStore(): NotificationStore
    fun screenAutomationEngine(): ScreenAutomationEngine
    fun audioSessionManager(): AudioSessionManager
    fun accessibilityBridgeState(): AccessibilityBridgeState
    fun toolRegistry(): ToolRegistry
    fun capabilityRegistry(): CapabilityRegistry
}
