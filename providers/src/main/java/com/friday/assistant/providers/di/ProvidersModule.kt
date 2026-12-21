package com.friday.assistant.providers.di

import com.friday.assistant.providers.FailoverProviderCoordinator
import com.friday.assistant.providers.LlmProvider
import com.friday.assistant.providers.PrivateModeInterceptor
import com.friday.assistant.settings.SettingsRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class ProvidersModule {

    @Binds
    @Singleton
    abstract fun bindLlmProvider(impl: FailoverProviderCoordinator): LlmProvider

    @Binds
    @Singleton
    abstract fun bindLocalInferenceBackend(
        impl: com.friday.assistant.providers.LiteRtLmBackend
    ): com.friday.assistant.core.intelligence.LocalInferenceBackend

    companion object {
        @Provides
        @Singleton
        fun provideOkHttpClient(settingsRepository: SettingsRepository): OkHttpClient = OkHttpClient.Builder()
            .addInterceptor(PrivateModeInterceptor { runBlocking { settingsRepository.settings.first().privateMode } })
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS) // WebSockets stay open while conversation is active
            .writeTimeout(15, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build().also { client ->
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
                    settingsRepository.settings.collect { if (it.privateMode) client.dispatcher.cancelAll() }
                }
            }
    }
}
