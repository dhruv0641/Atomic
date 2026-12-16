package com.friday.assistant.settings.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.crypto.SecretCipher
import com.friday.assistant.settings.EncryptedKeyVault
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.SettingsRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object SettingsModule {

    @Provides
    @Singleton
    @Named("settings_datastore")
    fun provideSettingsDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            produceFile = { File(context.noBackupFilesDir, "friday_datastore/settings.preferences_pb") }
        )

    @Provides
    @Singleton
    @Named("providers_datastore")
    fun provideProvidersDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            produceFile = { File(context.noBackupFilesDir, "friday_datastore/providers.preferences_pb") }
        )

    @Provides
    @Singleton
    fun provideEncryptedKeyVault(
        @ApplicationContext context: Context,
        secretCipher: SecretCipher
    ): EncryptedKeyVault = EncryptedKeyVault(
        vaultFile = File(context.noBackupFilesDir, "friday_vault/provider_keys.enc"),
        cipher = secretCipher
    )

    @Provides
    @Singleton
    fun provideSettingsRepository(
        @Named("settings_datastore") dataStore: DataStore<Preferences>,
        auditLogger: AuditLogger
    ): SettingsRepository = SettingsRepository(
        dataStore = dataStore,
        auditLogger = auditLogger
    )

    @Provides
    @Singleton
    fun provideProviderRepository(
        @Named("providers_datastore") dataStore: DataStore<Preferences>,
        keyVault: EncryptedKeyVault,
        auditLogger: AuditLogger
    ): ProviderRepository = ProviderRepository(
        dataStore = dataStore,
        keyVault = keyVault,
        auditLogger = auditLogger
    )
}
