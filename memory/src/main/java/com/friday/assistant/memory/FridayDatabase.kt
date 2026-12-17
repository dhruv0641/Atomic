package com.friday.assistant.memory

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        AuditLogEntity::class,
        MemoryItemEntity::class,
        ConversationHistoryEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class FridayDatabase : RoomDatabase() {
    abstract fun auditLogDao(): AuditLogDao
    abstract fun memoryItemDao(): MemoryItemDao
    abstract fun conversationHistoryDao(): ConversationHistoryDao

    companion object {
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
