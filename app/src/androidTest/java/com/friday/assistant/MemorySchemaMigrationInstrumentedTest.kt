package com.friday.assistant

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.memory.MemoryCategory
import com.friday.assistant.memory.FridayDatabase
import com.friday.assistant.memory.MemoryItemEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MemorySchemaMigrationInstrumentedTest {
    @Test
    fun encryptedV2UpgradePreservesRowsDefaultsAndUniqueKeys(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        System.loadLibrary("sqlcipher")
        val name = "memory_migration_${UUID.randomUUID()}.db"
        val passphrase = UUID.randomUUID().toString().toByteArray()
        val factory = SupportOpenHelperFactory(passphrase)
        // Frozen v2 schema: intentionally independent of the migrations under test.
        val helper = factory.create(SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE audit_logs (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, timestampMs INTEGER NOT NULL, category TEXT NOT NULL, action TEXT NOT NULL, summary TEXT NOT NULL, riskLevel TEXT NOT NULL, outcome TEXT NOT NULL)")
                    db.execSQL("CREATE TABLE memory_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, category TEXT NOT NULL, `key` TEXT NOT NULL, content TEXT NOT NULL, source TEXT NOT NULL, pinned INTEGER NOT NULL, createdAtMs INTEGER NOT NULL, updatedAtMs INTEGER NOT NULL, lastAccessedAtMs INTEGER NOT NULL)")
                    db.execSQL("CREATE UNIQUE INDEX index_memory_items_key ON memory_items (`key`)")
                    db.execSQL("CREATE TABLE conversation_history (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sessionId TEXT NOT NULL, isUser INTEGER NOT NULL, text TEXT NOT NULL, pathLabel TEXT NOT NULL, createdAtMs INTEGER NOT NULL)")
                    db.execSQL("CREATE INDEX index_conversation_history_createdAtMs ON conversation_history (createdAtMs)")
                    listOf("PREFERENCE", "CONTACT_ALIAS", "ROUTINE", "FACT", "NOTE").forEachIndexed { i, category ->
                        db.execSQL("INSERT INTO memory_items VALUES (?, ?, ?, ?, 'USER_MANUAL', 1, 100, 200, 300)",
                            arrayOf<Any>(i + 1, category, "legacy_$i", "Legacy content $i"))
                    }
                    db.execSQL("INSERT INTO audit_logs VALUES (7, 100, 'TEST', 'PRESERVED', 'Original audit', 'READ', 'SUCCESS')")
                    db.execSQL("INSERT INTO conversation_history VALUES (9, 'session', 1, 'Original history', 'Local', 100)")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build())
        try {
            helper.writableDatabase
        } finally {
            helper.close()
        }
        fun open() = Room.databaseBuilder(context, FridayDatabase::class.java, name)
            .addMigrations(FridayDatabase.MIGRATION_2_3, FridayDatabase.MIGRATION_3_4)
            .openHelperFactory(SupportOpenHelperFactory(passphrase.copyOf()))
            .build()
        var database = open()
        try {
            val rows = database.memoryItemDao().getAll()
            assertEquals(5, rows.size)
            rows.forEach { row ->
                assertTrue(row.id in 1L..5L)
                assertEquals("Legacy content ${row.id - 1}", row.content)
                assertEquals(100L, row.createdAtMs)
                assertEquals(200L, row.updatedAtMs)
                assertEquals(300L, row.lastAccessedAtMs)
                assertTrue(row.pinned)
                assertEquals("local", row.owner)
                assertEquals(1.0, row.confidence, 0.0)
                assertEquals(0.5, row.importance, 0.0)
                assertEquals("PRIVATE", row.sensitivity)
                assertEquals("UNTIL_DELETED", row.retentionPolicy)
                assertEquals("UNVERIFIED", row.verificationStatus)
                assertEquals("LOCAL_ONLY", row.synchronizationStatus)
                assertEquals("ACTIVE", row.deletionStatus)
                assertNull(row.expiresAtMs)
                assertNull(row.sourceReference)
                assertNull(row.embeddingModelVersion)
                assertEquals(row.category, row.toDomain().category.name)
            }
            assertEquals("PRESERVED", database.auditLogDao().observeRecent(10).first().single().action)
            assertEquals("Original history", database.conversationHistoryDao().observeRecent(10).first().single().text)
            // SQLite must still enforce the unique key index after ALTER TABLE.
            assertTrue(runCatching {
                database.openHelper.writableDatabase.execSQL(
                    "INSERT INTO memory_items (category, `key`, content, source, pinned, createdAtMs, updatedAtMs, lastAccessedAtMs) VALUES ('FACT', 'legacy_0', 'duplicate', 'USER_MANUAL', 0, 0, 0, 0)")
            }.isFailure)
            val categories = listOf(MemoryCategory.WORKING, MemoryCategory.EPISODIC,
                MemoryCategory.SEMANTIC, MemoryCategory.PROFILE, MemoryCategory.RELATIONSHIP,
                MemoryCategory.TASK, MemoryCategory.PROCEDURAL, MemoryCategory.HABIT,
                MemoryCategory.DOCUMENT, MemoryCategory.CROSS_DEVICE)
            categories.forEach { category ->
                database.memoryItemDao().upsert(MemoryItemEntity(
                    category = category.name, key = category.name, content = "New memory",
                    source = "USER_MANUAL", pinned = false, createdAtMs = 400,
                    updatedAtMs = 500, lastAccessedAtMs = 600, owner = "test-owner",
                    sourceReference = "document:42", confidence = 0.8, importance = 0.9,
                    sensitivity = "SENSITIVE", retentionPolicy = "EXPIRES",
                    expiresAtMs = 900, verificationStatus = "USER_CONFIRMED",
                    embeddingModelVersion = "local-v1", synchronizationStatus = "LOCAL_ONLY",
                    deletionStatus = "ACTIVE"))
            }
            assertEquals(5, database.memoryItemDao().retrievalCandidates("", 100, 1000).size)
            assertEquals(1, database.memoryItemDao().retrievalCandidates("legacy_0", 100, 1000).size)
            assertEquals(2, database.memoryItemDao().retrievalCandidates("", 2, 1000).size)
            assertTrue(database.memoryItemDao().retrievalCandidates("%", 100, 1000).isEmpty())
            database.close()
            database = open()
            categories.forEach { category ->
                val item = database.memoryItemDao().findByKey(category.name)!!.toDomain()
                assertEquals(category, item.category)
                assertEquals("test-owner", item.owner)
                assertEquals("document:42", item.sourceReference)
                assertEquals(0.8, item.confidence, 0.0)
                assertEquals(0.9, item.importance, 0.0)
                assertEquals("SENSITIVE", item.sensitivity)
                assertEquals("EXPIRES", item.retentionPolicy)
                assertEquals(900L, item.expiresAtMs)
                assertEquals("USER_CONFIRMED", item.verificationStatus)
                assertEquals("local-v1", item.embeddingModelVersion)
            }
        } finally {
            database.close()
            val bytes = context.getDatabasePath(name).readBytes()
            context.deleteDatabase(name)
            assertFalse(bytes.take(16).toByteArray().decodeToString().startsWith("SQLite format 3"))
            assertFalse(bytes.decodeToString().contains("Legacy content"))
        }
    }
}
