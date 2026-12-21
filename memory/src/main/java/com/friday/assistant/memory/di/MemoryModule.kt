package com.friday.assistant.memory.di

import android.content.Context
import androidx.room.Room
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.crypto.SecretCipher
import com.friday.assistant.core.memory.MemoryStore
import com.friday.assistant.memory.AuditLogDao
import com.friday.assistant.memory.AuditLoggerImpl
import com.friday.assistant.memory.ConversationHistoryDao
import com.friday.assistant.memory.FridayDatabase
import com.friday.assistant.memory.MemoryItemDao
import com.friday.assistant.memory.MemoryRepositoryImpl
import com.friday.assistant.memory.SqlCipherPassphraseProvider
import com.friday.assistant.settings.SettingsRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class MemoryModule {

    @Binds
    @Singleton
    abstract fun bindMemoryStore(impl: MemoryRepositoryImpl): MemoryStore

    @Binds
    @Singleton
    abstract fun bindAutomationStore(impl: com.friday.assistant.memory.AutomationRepositoryImpl): com.friday.assistant.core.automation.AutomationStore

    companion object {
        private const val DB_NAME = "friday_encrypted.db"

        @Provides
        @Singleton
        fun provideDatabase(
            @ApplicationContext context: Context,
            secretCipher: SecretCipher
        ): FridayDatabase {
            System.loadLibrary("sqlcipher")
            val passphraseProvider = SqlCipherPassphraseProvider(
                keyFile = SqlCipherPassphraseProvider.defaultKeyFile(context),
                cipher = secretCipher
            )
            val factory = SupportOpenHelperFactory(passphraseProvider.getOrCreatePassphrase())
            return Room.databaseBuilder(
                context.applicationContext,
                FridayDatabase::class.java,
                DB_NAME
            )
                .addMigrations(FridayDatabase.MIGRATION_1_2, FridayDatabase.MIGRATION_2_3, FridayDatabase.MIGRATION_3_4)
                .openHelperFactory(factory)
                .build()
        }

        @Provides
        fun provideAutomationDao(database: FridayDatabase): com.friday.assistant.memory.AutomationDao = database.automationDao()

        @Provides
        fun provideAuditLogDao(database: FridayDatabase): AuditLogDao =
            database.auditLogDao()

        @Provides
        fun provideMemoryItemDao(database: FridayDatabase): MemoryItemDao =
            database.memoryItemDao()

        @Provides
        fun provideConversationHistoryDao(database: FridayDatabase): ConversationHistoryDao =
            database.conversationHistoryDao()

        @Provides
        @Singleton
        fun provideAuditLogger(
            auditLogDao: AuditLogDao,
            settingsRepository: dagger.Lazy<SettingsRepository>
        ): AuditLogger = AuditLoggerImpl(
            auditLogDao = auditLogDao,
            isPrivateMode = { settingsRepository.get().settings.first().privateMode },
            persistenceGate = { block -> settingsRepository.get().withPrivacyWrite { block() } }
        )
    }
}
