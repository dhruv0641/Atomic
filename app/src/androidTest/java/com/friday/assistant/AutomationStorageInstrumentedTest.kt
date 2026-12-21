package com.friday.assistant

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.automation.*
import com.friday.assistant.memory.*
import com.friday.assistant.settings.SettingsRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AutomationStorageInstrumentedTest {
    @Test fun encryptedV3UpgradePreservesDataAndRulesEnforceRevisionDedupLimitsAndPrivacy(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        System.loadLibrary("sqlcipher")
        val production = dagger.hilt.android.EntryPointAccessors.fromApplication(context, PrivacyBoundaryDependencies::class.java).automationStore()
        assertNull(production.getRule("missing_" + UUID.randomUUID()))
        val name = "automation_migration_${UUID.randomUUID()}.db"
        val key = UUID.randomUUID().toString().toByteArray()
        val folder = File(context.cacheDir, "automation_settings_${UUID.randomUUID()}").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(folder, "settings.preferences_pb") })
        val legacy = SupportOpenHelperFactory(key.copyOf()).create(SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name).callback(object : SupportSQLiteOpenHelper.Callback(3) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    // Frozen v3 schema, independent of MIGRATION_3_4.
                    db.execSQL("CREATE TABLE audit_logs (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, timestampMs INTEGER NOT NULL, category TEXT NOT NULL, action TEXT NOT NULL, summary TEXT NOT NULL, riskLevel TEXT NOT NULL, outcome TEXT NOT NULL)")
                    db.execSQL("""CREATE TABLE memory_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        category TEXT NOT NULL, `key` TEXT NOT NULL, content TEXT NOT NULL, source TEXT NOT NULL,
                        pinned INTEGER NOT NULL, createdAtMs INTEGER NOT NULL, updatedAtMs INTEGER NOT NULL, lastAccessedAtMs INTEGER NOT NULL,
                        owner TEXT NOT NULL DEFAULT 'local', sourceReference TEXT DEFAULT NULL, confidence REAL NOT NULL DEFAULT 1.0,
                        importance REAL NOT NULL DEFAULT 0.5, sensitivity TEXT NOT NULL DEFAULT 'PRIVATE',
                        retentionPolicy TEXT NOT NULL DEFAULT 'UNTIL_DELETED', expiresAtMs INTEGER DEFAULT NULL,
                        verificationStatus TEXT NOT NULL DEFAULT 'UNVERIFIED', embeddingModelVersion TEXT DEFAULT NULL,
                        synchronizationStatus TEXT NOT NULL DEFAULT 'LOCAL_ONLY', deletionStatus TEXT NOT NULL DEFAULT 'ACTIVE')""")
                    db.execSQL("CREATE UNIQUE INDEX index_memory_items_key ON memory_items (`key`)")
                    db.execSQL("CREATE TABLE conversation_history (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sessionId TEXT NOT NULL, isUser INTEGER NOT NULL, text TEXT NOT NULL, pathLabel TEXT NOT NULL, createdAtMs INTEGER NOT NULL)")
                    db.execSQL("CREATE INDEX index_conversation_history_createdAtMs ON conversation_history (createdAtMs)")
                    db.execSQL("INSERT INTO memory_items (id, category, `key`, content, source, pinned, createdAtMs, updatedAtMs, lastAccessedAtMs) VALUES (41, 'FACT', 'migration_sentinel', 'Preserved v3 fact', 'USER_MANUAL', 1, 100, 200, 300)")
                    db.execSQL("INSERT INTO audit_logs VALUES (42, 100, 'TEST', 'V3_PRESERVED', 'Original audit', 'READ', 'SUCCESS')")
                    db.execSQL("INSERT INTO conversation_history VALUES (43, 'fixture', 1, 'Original v3 history', 'Local', 100)")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build())
        legacy.writableDatabase
        legacy.close()
        fun open() = Room.databaseBuilder(context, FridayDatabase::class.java, name)
            .addMigrations(FridayDatabase.MIGRATION_3_4)
            .openHelperFactory(SupportOpenHelperFactory(key.copyOf())).build()
        var database = open()
        try {
            assertEquals("Preserved v3 fact", database.memoryItemDao().findById(41)!!.content)
            assertEquals("V3_PRESERVED", database.auditLogDao().observeRecent(10).first().single().action)
            assertEquals("Original v3 history", database.conversationHistoryDao().getRecent(10).single().text)
            assertEquals(4, database.openHelper.readableDatabase.version)
            var store = AutomationRepositoryImpl(database, database.automationDao(), settings)
            val draft = AutomationRule(title = "Stored routine fixture",
                trigger = AutomationTrigger.Schedule(450, zoneId = "Asia/Kolkata"),
                actions = listOf(AutomationAction("device_diagnostics")), enabled = true,
                conditions = AutomationConditions(charging = true, unmeteredNetwork = true),
                permissions = setOf("android.permission.POST_NOTIFICATIONS"),
                quietHours = AutomationQuietHours(1380, 420, "Asia/Kolkata"),
                cooldownMs = 60_000, maxExecutions = 3, expiresAtMs = System.currentTimeMillis() + 3_600_000)
            val saved = (store.saveDraft(draft) as AutomationWriteResult.Saved).rule
            assertFalse("Creating a definition cannot activate it", saved.enabled)
            assertTrue(saved.instanceId.isNotBlank())
            val enabled = (store.setEnabled(saved.id, saved.instanceId, true, saved.revision) as AutomationWriteResult.Saved).rule
            database.close()
            database = open()
            store = AutomationRepositoryImpl(database, database.automationDao(), settings)
            assertEquals(enabled, store.getRule(enabled.id))

            val now = System.currentTimeMillis() + 1000
            val secondStore = AutomationRepositoryImpl(database, database.automationDao(), settings)
            val claims = coroutineScope {
                listOf(async(Dispatchers.IO) { store.claimRun(enabled.id, enabled.instanceId, enabled.revision, "event:1", now) },
                    async(Dispatchers.IO) { secondStore.claimRun(enabled.id, enabled.instanceId, enabled.revision, "event:1", now) }).awaitAll()
            }
            val first = claims.filterIsInstance<AutomationClaimResult.Claimed>().single()
            assertEquals(1, claims.count { it == AutomationClaimResult.Duplicate })
            assertEquals(1, store.getRule(enabled.id)!!.executionCount)
            assertTrue(store.claimRun(enabled.id, enabled.instanceId, enabled.revision, "event:early", now + 1) is AutomationClaimResult.Skipped)
            assertTrue(store.claimRun(enabled.id, enabled.instanceId, enabled.revision, "event:rollback", now - 1) is AutomationClaimResult.Skipped)
            assertTrue(store.finishRun(first.run.id, AutomationRunStatus.SUCCEEDED, "FIXTURE", now + 10))
            assertFalse(store.finishRun(first.run.id, AutomationRunStatus.FAILED, "REPLAY", now + 20))
            val second = store.claimRun(enabled.id, enabled.instanceId, enabled.revision, "event:2", now + 60_000) as AutomationClaimResult.Claimed
            assertTrue(store.finishRun(second.run.id, AutomationRunStatus.NEEDS_USER, "CONFIRMATION_REQUIRED", now + 60_010))
            assertNull(store.recentRuns(enabled.id).first().completedAtMs)
            assertTrue(store.finishRun(second.run.id, AutomationRunStatus.CANCELLED, "USER_CANCELLED", now + 60_020))
            val third = store.claimRun(enabled.id, enabled.instanceId, enabled.revision, "event:3", now + 120_000) as AutomationClaimResult.Claimed
            assertTrue(store.claimRun(enabled.id, enabled.instanceId, enabled.revision, "event:4", now + 180_000) is AutomationClaimResult.Skipped)
            assertEquals(3, store.recentRuns(enabled.id).size)

            val edit = (store.saveDraft(store.getRule(enabled.id)!!.copy(title = "Edited fixture", maxExecutions = 4),
                enabled.revision) as AutomationWriteResult.Saved).rule
            assertFalse(edit.enabled)
            assertEquals(3, edit.executionCount)
            assertTrue(store.setEnabled(edit.id, edit.instanceId, true, enabled.revision) is AutomationWriteResult.Conflict)
            val active = (store.setEnabled(edit.id, edit.instanceId, true, edit.revision) as AutomationWriteResult.Saved).rule
            assertEquals(AutomationClaimResult.Skipped("STALE_RULE"),
                store.claimRun(active.id, active.instanceId, enabled.revision, "stale", now + 180_000))
            val before = database.automationDao().findRule(active.id)
            settings.update { it.copy(privateMode = true) }
            assertTrue(store.saveDraft(draft.copy(id = UUID.randomUUID().toString())) is AutomationWriteResult.Rejected)
            assertTrue(store.setEnabled(active.id, active.instanceId, false, active.revision) is AutomationWriteResult.Rejected)
            assertFalse(store.deleteRule(active.id, active.instanceId, active.revision))
            assertEquals(AutomationClaimResult.Skipped("PRIVATE_MODE"),
                store.claimRun(active.id, active.instanceId, active.revision, "private", now + 180_000))
            assertFalse(store.finishRun(third.run.id, AutomationRunStatus.SUCCEEDED, "PRIVATE", now + 120_010))
            assertEquals(before, database.automationDao().findRule(active.id))
            assertEquals(3, store.recentRuns(active.id).size)
            settings.update { it.copy(privateMode = false) }
            assertTrue(store.finishRun(third.run.id, AutomationRunStatus.AMBIGUOUS, "INTERRUPTED", now + 120_020))
            assertFalse(store.deleteRule(active.id, active.instanceId, edit.revision))
            assertTrue(store.deleteRule(active.id, active.instanceId, active.revision))
            assertTrue(store.recentRuns(active.id).isEmpty())
            assertEquals("Preserved v3 fact", database.memoryItemDao().findById(41)!!.content)

            val replacement = (store.saveDraft(draft.copy(instanceId = "")) as AutomationWriteResult.Saved).rule
            assertNotEquals(active.instanceId, replacement.instanceId)
            val replacementActive = (store.setEnabled(replacement.id, replacement.instanceId, true, replacement.revision) as AutomationWriteResult.Saved).rule
            assertEquals(enabled.revision, replacementActive.revision)
            assertEquals(AutomationClaimResult.Skipped("STALE_RULE"),
                store.claimRun(enabled.id, enabled.instanceId, enabled.revision, "old-instance", now + 180_000))
        } finally {
            database.close()
            scope.coroutineContext[Job]!!.cancelAndJoin()
            folder.deleteRecursively()
            val encrypted = context.getDatabasePath(name).readBytes()
            context.deleteDatabase(name)
            key.fill(0)
            assertFalse(encrypted.take(16).toByteArray().decodeToString().startsWith("SQLite format 3"))
            assertFalse(encrypted.decodeToString().contains("Stored routine fixture"))
            assertFalse(encrypted.decodeToString().contains("Preserved v3 fact"))
        }
    }

    @Test fun ruleQuotaAndExpirationRejectAdditionalWritesAndClaims(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        System.loadLibrary("sqlcipher")
        val name = "automation_limits_${UUID.randomUUID()}.db"
        val folder = File(context.cacheDir, "automation_limits_${UUID.randomUUID()}").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(folder, "settings.preferences_pb") })
        val database = Room.databaseBuilder(context, FridayDatabase::class.java, name)
            .openHelperFactory(SupportOpenHelperFactory(UUID.randomUUID().toString().toByteArray())).build()
        try {
            val store = AutomationRepositoryImpl(database, database.automationDao(), settings)
            val expires = System.currentTimeMillis() + 60_000
            val rule = AutomationRule(title = "Expiry fixture", trigger = AutomationTrigger.Manual,
                actions = listOf(AutomationAction("device_diagnostics")), expiresAtMs = expires)
            val draft = (store.saveDraft(rule) as AutomationWriteResult.Saved).rule
            val active = (store.setEnabled(draft.id, draft.instanceId, true, draft.revision) as AutomationWriteResult.Saved).rule
            assertTrue(store.claimRun(active.id, active.instanceId, active.revision, "expired", expires) is AutomationClaimResult.Skipped)
            assertEquals(0, store.getRule(active.id)!!.executionCount)
            repeat(AutomationRepositoryImpl.MAX_RULES - 1) {
                assertTrue(store.saveDraft(rule.copy(id = UUID.randomUUID().toString(), expiresAtMs = null)) is AutomationWriteResult.Saved)
            }
            assertTrue(store.saveDraft(rule.copy(id = UUID.randomUUID().toString())) is AutomationWriteResult.Rejected)
            assertEquals(AutomationRepositoryImpl.MAX_RULES, database.automationDao().countRules())
        } finally {
            database.close()
            scope.coroutineContext[Job]!!.cancelAndJoin()
            folder.deleteRecursively()
            context.deleteDatabase(name)
        }
    }
}
