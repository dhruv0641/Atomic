package com.friday.assistant.wake.di

import com.friday.assistant.wake.SherpaWakeWordEngine
import com.friday.assistant.wake.WakeWordEngine
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class WakeModule {

    @Binds
    @Singleton
    abstract fun bindWakeWordEngine(impl: SherpaWakeWordEngine): WakeWordEngine
}
