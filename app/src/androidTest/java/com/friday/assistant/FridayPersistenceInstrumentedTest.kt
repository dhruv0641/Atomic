package com.friday.assistant

import android.content.pm.ApplicationInfo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.crypto.KeystoreCryptoManager
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.memory.AuditLoggerImpl
import com.friday.assistant.memory.FridayDatabase
import com.friday.assistant.memory.SqlCipherPassphraseProvider
import com.friday.assistant.settings.EncryptedKeyVault
import com.friday.assistant.settings.ProviderConfig
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.ProviderType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class FridayPersistenceInstrumentedTest {

    @Test
    fun appPackageAndAllowBackupDisabledAreConfigured() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.friday.assistant", context.packageName)
        val allowBackup = (context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP) != 0
        assertFalse("android:allowBackup must be false", allowBackup)
    }

    @Test
    fun twoProvidersWithHardwareKeystoreEncryptionSurviveRepositoryReload(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testDir = File(context.noBackupFilesDir, "instrumented_test_vault").apply {
            deleteRecursively()
            mkdirs()
        }
        val dsFile = File(testDir, "providers.preferences_pb")
        val vaultFile = File(testDir, "keys.enc")
        val cipher = KeystoreCryptoManager()

        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo1 = ProviderRepository(
            dataStore = PreferenceDataStoreFactory.create(scope = scope1) { dsFile },
            keyVault = EncryptedKeyVault(vaultFile, cipher)
        )

        val key1 = "AIzaSyInstrumentedTestKeyOne1111"
        val key2 = "sk-proj-InstrumentedTestKeyTwo2222"

        repo1.saveProvider(
            ProviderConfig(
                id = "p1",
                name = "Gemini Live",
                type = ProviderType.GEMINI_LIVE,
                baseUrl = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
                model = "gemini-4-live",
                priority = 1
            ),
            newApiKey = key1
        )
        repo1.saveProvider(
            ProviderConfig(
                id = "p2",
                name = "OpenAI Realtime",
                type = ProviderType.OPENAI_REALTIME,
                baseUrl = "wss://api.openai.com/v1/realtime",
                model = "gpt-realtime-2.1",
                priority = 2
            ),
            newApiKey = key2
        )

        val rawCipherFile = vaultFile.readBytes().decodeToString()
        assertFalse(rawCipherFile.contains(key1))
        assertFalse(rawCipherFile.contains(key2))
        scope1.cancel()

        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo2 = ProviderRepository(
            dataStore = PreferenceDataStoreFactory.create(scope = scope2) { dsFile },
            keyVault = EncryptedKeyVault(vaultFile, cipher)
        )
        val reloaded = repo2.providers.first()
        assertEquals(2, reloaded.size)
        assertEquals(key1, repo2.getDecryptedApiKey("p1"))
        assertEquals(key2, repo2.getDecryptedApiKey("p2"))
        scope2.cancel()
        testDir.deleteRecursively()
    }

    @Test
    fun sqlCipherDatabaseEncryptsAuditLogWithKeystorePassphrase(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        System.loadLibrary("sqlcipher")

        val dbName = "friday_test_encrypted.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.delete()
        val keyFile = File(context.noBackupFilesDir, "test_db_key.enc").apply { delete() }

        val passphraseProvider = SqlCipherPassphraseProvider(keyFile, KeystoreCryptoManager())
        val db = Room.databaseBuilder(context, FridayDatabase::class.java, dbName)
            .openHelperFactory(SupportOpenHelperFactory(passphraseProvider.getOrCreatePassphrase()))
            .build()

        val logger = AuditLoggerImpl(db.auditLogDao())
        val sentinel = "UNIQUE_AUDIT_ENTRY_TEST_7744"
        logger.log(
            AuditEvent(
                category = "TEST",
                action = "VERIFY_SQLCIPHER",
                summary = sentinel,
                riskLevel = RiskLevel.READ,
                outcome = "SUCCESS"
            )
        )

        val rows = logger.observeRecent(10).first()
        assertTrue(rows.any { it.summary == sentinel })
        db.close()

        // Encrypted SQLite file header must NOT start with plain SQLite magic string
        val header = dbFile.readBytes().take(16).toByteArray().decodeToString()
        assertFalse(header.startsWith("SQLite format 3"))

        dbFile.delete()
        keyFile.delete()
    }
}
