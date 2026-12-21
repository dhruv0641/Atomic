package com.friday.assistant.plugins.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.friday.assistant.core.crypto.SecretCipher
import com.friday.assistant.plugins.CalculatorPlugin
import com.friday.assistant.plugins.ClipboardPlugin
import com.friday.assistant.plugins.DeviceDiagnosticsPlugin
import com.friday.assistant.plugins.FridayPlugin
import com.friday.assistant.plugins.McpClient
import com.friday.assistant.settings.EncryptedKeyVault
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.io.File
import okhttp3.OkHttpClient
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class PluginsBindingsModule {
    @Binds @IntoSet abstract fun bindCalculatorPlugin(impl: CalculatorPlugin): FridayPlugin
    @Binds @IntoSet abstract fun bindDeviceDiagnosticsPlugin(impl: DeviceDiagnosticsPlugin): FridayPlugin
    @Binds @IntoSet abstract fun bindClipboardPlugin(impl: ClipboardPlugin): FridayPlugin
    @Binds @IntoSet abstract fun bindCompanionPlugin(impl: com.friday.assistant.plugins.companion.CompanionPlugin): FridayPlugin
}

@Module
@InstallIn(SingletonComponent::class)
object PluginsModule {

    @Provides
    @Singleton
    @Named("plugins_datastore")
    fun providePluginsDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            produceFile = { File(context.noBackupFilesDir, "friday_datastore/plugins.preferences_pb") }
        )

    @Provides
    @Singleton
    @Named("mcp_vault")
    fun provideMcpKeyVault(
        @ApplicationContext context: Context,
        secretCipher: SecretCipher
    ): EncryptedKeyVault = EncryptedKeyVault(
        vaultFile = File(context.noBackupFilesDir, "friday_vault/mcp_keys.enc"),
        cipher = secretCipher
    )

    @Provides
    @Singleton
    fun provideMcpClient(httpClient: OkHttpClient): McpClient = McpClient(
        httpClient.newBuilder().readTimeout(30, java.util.concurrent.TimeUnit.SECONDS).build()
    )
}
