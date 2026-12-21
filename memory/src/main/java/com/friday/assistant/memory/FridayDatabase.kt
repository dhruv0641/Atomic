package com.friday.assistant.memory

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        AuditLogEntity::class,
        MemoryItemEntity::class,
        ConversationHistoryEntity::class,
        AutomationRuleEntity::class,
        AutomationRunEntity::class
    ],
    version = 4,
    exportSchema = true
)
abstract class FridayDatabase : RoomDatabase() {
    abstract fun auditLogDao(): AuditLogDao
    abstract fun memoryItemDao(): MemoryItemDao
    abstract fun conversationHistoryDao(): ConversationHistoryDao
    abstract fun automationDao(): AutomationDao

    companion object {
        /** Additive automation tables; existing memory/history/audit rows are untouched. */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS automation_rules (
                    id TEXT NOT NULL PRIMARY KEY, instanceId TEXT NOT NULL, payload TEXT NOT NULL, triggerKind TEXT NOT NULL,
                    schemaVersion INTEGER NOT NULL DEFAULT 1, revision INTEGER NOT NULL, enabled INTEGER NOT NULL DEFAULT 0,
                    createdAtMs INTEGER NOT NULL, updatedAtMs INTEGER NOT NULL, executionCount INTEGER NOT NULL DEFAULT 0,
                    maxExecutions INTEGER NOT NULL, cooldownMs INTEGER NOT NULL,
                    expiresAtMs INTEGER DEFAULT NULL, lastExecutionAtMs INTEGER DEFAULT NULL)""")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_automation_rules_enabled_triggerKind ON automation_rules (enabled, triggerKind)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_automation_rules_updatedAtMs ON automation_rules (updatedAtMs)")
                db.execSQL("""CREATE TABLE IF NOT EXISTS automation_runs (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, ruleId TEXT NOT NULL, ruleRevision INTEGER NOT NULL,
                    occurrenceKey TEXT NOT NULL, startedAtMs INTEGER NOT NULL, completedAtMs INTEGER DEFAULT NULL,
                    status TEXT NOT NULL, reasonCode TEXT DEFAULT NULL,
                    FOREIGN KEY(ruleId) REFERENCES automation_rules(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_automation_runs_ruleId_occurrenceKey ON automation_runs (ruleId, occurrenceKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_automation_runs_startedAtMs ON automation_runs (startedAtMs)")
            }
        }

        /** Additive upgrade: legacy category names, IDs and user content remain intact. */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE memory_items ADD COLUMN `owner` TEXT NOT NULL DEFAULT 'local'")
                db.execSQL("ALTER TABLE memory_items ADD COLUMN `sourceReference` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE memory_items ADD COLUMN `confidence` REAL NOT NULL DEFAULT 1.0")
                db.execSQL("ALTER TABLE memory_items ADD COLUMN `importance` REAL NOT NULL DEFAULT 0.5")
                db.execSQL("ALTER TABLE memory_items ADD COLUMN `sensitivity` TEXT NOT NULL DEFAULT 'PRIVATE'")
                db.execSQL("ALTER TABLE memory_items ADD COLUMN `retentionPolicy` TEXT NOT NULL DEFAULT 'UNTIL_DELETED'")
                db.execSQL("ALTER TABLE memory_items ADD COLUMN `expiresAtMs` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE memory_items ADD COLUMN `verificationStatus` TEXT NOT NULL DEFAULT 'UNVERIFIED'")
                db.execSQL("ALTER TABLE memory_items ADD COLUMN `embeddingModelVersion` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE memory_items ADD COLUMN `synchronizationStatus` TEXT NOT NULL DEFAULT 'LOCAL_ONLY'")
                db.execSQL("ALTER TABLE memory_items ADD COLUMN `deletionStatus` TEXT NOT NULL DEFAULT 'ACTIVE'")
            }
        }

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `memory_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `category` TEXT NOT NULL,
                        `key` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `source` TEXT NOT NULL,
                        `pinned` INTEGER NOT NULL,
                        `createdAtMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        `lastAccessedAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_memory_items_key` ON `memory_items` (`key`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `conversation_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `isUser` INTEGER NOT NULL,
                        `text` TEXT NOT NULL,
                        `pathLabel` TEXT NOT NULL,
                        `createdAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_conversation_history_createdAtMs` ON `conversation_history` (`createdAtMs`)"
                )
            }
        }
    }
}
