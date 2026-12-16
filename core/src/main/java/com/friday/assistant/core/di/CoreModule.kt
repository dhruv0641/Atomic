package com.friday.assistant.core.di

import com.friday.assistant.core.crypto.KeystoreCryptoManager
import com.friday.assistant.core.crypto.SecretCipher
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class CoreModule {

    @Binds
    @Singleton
    abstract fun bindSecretCipher(impl: KeystoreCryptoManager): SecretCipher
}
