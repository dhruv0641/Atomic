package com.friday.assistant

import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.memory.MemoryStore
import com.friday.assistant.settings.SettingsRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient

@EntryPoint
@InstallIn(SingletonComponent::class)
interface PrivacyBoundaryDependencies {
    fun settingsRepository(): SettingsRepository
    fun memoryStore(): MemoryStore
    fun automationStore(): com.friday.assistant.core.automation.AutomationStore
    fun auditLogger(): AuditLogger
    fun httpClient(): OkHttpClient
    fun providerRepository(): com.friday.assistant.settings.ProviderRepository
    fun modelRouter(): com.friday.assistant.providers.ModelRouter
    fun visionClient(): com.friday.assistant.ui.vision.VisionModelClient
    fun voiceGateway(): com.friday.assistant.core.automation.AutomationVoiceGateway
    fun contextSource(): com.friday.assistant.system.automation.AutomationContextSource
    fun companionClient(): com.friday.assistant.plugins.companion.CompanionClient
    fun companionPairingStore(): com.friday.assistant.plugins.companion.CompanionPairingStore
}

