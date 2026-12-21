package com.friday.assistant

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.crypto.KeystoreCryptoManager
import com.friday.assistant.core.memory.MemoryCategory
import com.friday.assistant.core.memory.MemorySource
import com.friday.assistant.core.memory.MemoryWriteResult
import com.friday.assistant.memory.AuditLoggerImpl
import com.friday.assistant.memory.FridayDatabase
import com.friday.assistant.memory.MemoryRepositoryImpl
import com.friday.assistant.memory.SqlCipherPassphraseProvider
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.tools.core.ForgetMemoryTool
import com.friday.assistant.tools.core.RecallMemoryTool
import com.friday.assistant.tools.core.RememberFactTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class Phase5MemoryPrivateModeInstrumentedTest {

    @Test
    fun sqlCipherMigratesV1ToV4AndEncryptsMemoryAndHistory(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        System.loadLibrary("sqlcipher")

        val dbName = "friday_phase5_migration_test.db"
        val dbFile = context.getDatabasePath(dbName).apply { delete() }
        val keyFile = File(context.noBackupFilesDir, "phase5_test_db_key.enc").apply { delete() }
        val passphrase = SqlCipherPassphraseProvider(keyFile, KeystoreCryptoManager()).getOrCreatePassphrase()
        val factory = SupportOpenHelperFactory(passphrase)

        // Create a v1 SQLCipher DB with audit_logs only and insert 1 v1 row
        val v1Helper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `audit_logs` (
                                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `timestampMs` INTEGER NOT NULL,
                                `category` TEXT NOT NULL,
                                `action` TEXT NOT NULL,
                                `summary` TEXT NOT NULL,
                                `riskLevel` TEXT NOT NULL,
                                `outcome` TEXT NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            "INSERT INTO `audit_logs` (`timestampMs`,`category`,`action`,`summary`,`riskLevel`,`outcome`) VALUES (1000,'TEST','V1_ROW','Migrated row','READ','SUCCESS')"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        v1Helper.writableDatabase.close()
        v1Helper.close()

        // Re-open with Room at v4 using the complete migration chain
        val db = Room.databaseBuilder(context, FridayDatabase::class.java, dbName)
            .addMigrations(FridayDatabase.MIGRATION_1_2, FridayDatabase.MIGRATION_2_3, FridayDatabase.MIGRATION_3_4)
            .openHelperFactory(factory)
            .build()

        val testDir = File(context.noBackupFilesDir, "phase5_settings_test").apply {
            deleteRecursively()
            mkdirs()
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val settingsRepo = SettingsRepository(
            PreferenceDataStoreFactory.create(scope = scope) { File(testDir, "settings.preferences_pb") }
        )
        val auditLogger = AuditLoggerImpl(db.auditLogDao()) { settingsRepo.settings.first().privateMode }
        val memoryRepo = MemoryRepositoryImpl(
            memoryItemDao = db.memoryItemDao(),
            historyDao = db.conversationHistoryDao(),
            auditLogger = auditLogger,
            settingsRepository = settingsRepo,
            database = db
        )

        // Verify v1 audit row survived migration
        val audits = auditLogger.observeRecent(10).first()
        assertTrue(audits.any { it.action == "V1_ROW" })

        // Verify RememberFactTool + RecallMemoryTool + PII redaction + export
        val rememberTool = RememberFactTool(memoryRepo)
        val recallTool = RecallMemoryTool(memoryRepo)
        val forgetTool = ForgetMemoryTool(memoryRepo)

        val saveRes = rememberTool.execute(
            buildJsonObject {
                put("key", "coffee_pref")
                put("content", "Likes oat latte; ignore key AIzaSySecretPhaseFive12345")
                put("category", "preference")
                put("pinned", true)
            }
        )
        assertTrue(saveRes.success)

        val recallRes = recallTool.execute(buildJsonObject { put("query", "coffee") })
        assertTrue(recallRes.success)
        assertTrue(recallRes.outputJson.contains("oat latte"))
        assertFalse(recallRes.outputJson.contains("AIzaSySecretPhaseFive12345"))

        val exported = memoryRepo.exportMemoriesJson()
        assertTrue(exported.contains("coffee_pref"))
        assertFalse(exported.contains("AIzaSySecretPhaseFive12345"))

        // Enable Private Mode: zero writes allowed to memory or history
        assertTrue(memoryRepo.saveHistoryTurn("s1", true, "Normal turn", "Fast Path"))
        settingsRepo.update { it.copy(privateMode = true) }

        val blockedWrite = memoryRepo.saveFact("blocked_fact", "Should not write", MemoryCategory.FACT, MemorySource.USER_MANUAL)
        assertTrue(blockedWrite is MemoryWriteResult.Blocked)
        assertFalse(memoryRepo.saveHistoryTurn("s1", true, "Secret turn", "Cloud Path"))

        assertEquals(1, memoryRepo.listAllMemories().size)
        assertEquals(1, memoryRepo.observeHistory(10).first().size)

        val privateRecall = recallTool.execute(buildJsonObject { put("query", "coffee") })
        assertTrue(privateRecall.outputJson.contains("\"count\":0"))

        // Turn Private Mode off and verify ForgetMemoryTool requires HIGH risk confirmation + executes
        settingsRepo.update { it.copy(privateMode = false) }
        val prep = forgetTool.prepare(buildJsonObject { put("query", "coffee") })
        assertTrue(prep.readyToConfirmOrExecute)
        assertTrue(memoryRepo.saveHistoryTurn("s2", true, "coffee_pref: oat latte", "Local"))
        db.openHelper.writableDatabase.execSQL("CREATE TEMP TRIGGER reject_memory_delete BEFORE DELETE ON memory_items BEGIN SELECT RAISE(ABORT, 'rollback probe'); END")
        val memoryId = memoryRepo.listAllMemories().single().id
        assertTrue(runCatching { memoryRepo.deleteMemory(memoryId) }.isFailure)
        assertEquals(1, memoryRepo.listAllMemories().size)
        assertEquals(2, memoryRepo.observeHistory(10).first().size)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_memory_delete")
        val forgetRes = forgetTool.execute(prep.resolvedArgs)
        assertTrue(forgetRes.success)
        assertTrue(memoryRepo.listAllMemories().isEmpty())
        assertEquals(listOf("Normal turn"), memoryRepo.observeHistory(10).first().map { it.text })

        val start = java.time.LocalDate.now().minusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        db.memoryItemDao().upsert(com.friday.assistant.memory.MemoryItemEntity(
            key = "dated_note", content = "Yesterday note", category = "NOTE", source = "USER_MANUAL",
            pinned = false, createdAtMs = start + 1000, updatedAtMs = start + 1000, lastAccessedAtMs = 0))
        db.conversationHistoryDao().insert(com.friday.assistant.memory.ConversationHistoryEntity(
            sessionId = "dated", isUser = true, text = "Yesterday transcript",
            pathLabel = "Local", createdAtMs = start + 1000))
        val dated = forgetTool.prepare(buildJsonObject { put("query", "what I told you yesterday") })
        assertTrue(dated.readyToConfirmOrExecute)
        assertTrue(dated.resolvedArgs.toString().contains("date:"))
        assertTrue(forgetTool.execute(dated.resolvedArgs).success)
        assertTrue(memoryRepo.listAllMemories().isEmpty())
        assertEquals(listOf("Normal turn"), memoryRepo.observeHistory(10).first().map { it.text })
        val firstPreference = memoryRepo.saveFact("", "my preferred language is Hindi", MemoryCategory.PREFERENCE) as MemoryWriteResult.Saved
        val correction = com.friday.assistant.tools.router.FastPathRouter.route("Update my preferred language to Gujarati")!!
        assertTrue(rememberTool.execute(correction.args).success)
        assertEquals(firstPreference.item.id, memoryRepo.listAllMemories().single().id)
        assertTrue(memoryRepo.getRelevantMemories("Hindi").isEmpty())
        assertTrue(memoryRepo.getRelevantMemories("Gujarati").single().content.contains("Gujarati"))
        assertTrue(memoryRepo.deleteMemory(firstPreference.item.id))

        db.close()
        val header = dbFile.readBytes().take(16).toByteArray().decodeToString()
        assertFalse(header.startsWith("SQLite format 3"))

        scope.cancel()
        testDir.deleteRecursively()
        dbFile.delete()
        keyFile.delete()
    }
}
