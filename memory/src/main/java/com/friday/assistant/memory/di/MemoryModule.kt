package com.friday.assistant.memory.di

import android.content.Context
import androidx.room.Room
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.crypto.SecretCipher
import com.friday.assistant.memory.AuditLogDao
import com.friday.assistant.memory.AuditLoggerImpl
import com.friday.assistant.memory.FridayDatabase
import com.friday.assistant.memory.SqlCipherPassphraseProvider
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class MemoryModule {

    @Binds
    @Singleton
    abstract fun bindAuditLogger(impl: AuditLoggerImpl): AuditLogger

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
                .openHelperFactory(factory)
                .build()
        }

        @Provides
        fun provideAuditLogDao(database: FridayDatabase): AuditLogDao =
            database.auditLogDao()
    }
}
