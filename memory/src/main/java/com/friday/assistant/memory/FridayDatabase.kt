package com.friday.assistant.memory

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [AuditLogEntity::class],
    version = 1,
    exportSchema = false
)
abstract class FridayDatabase : RoomDatabase() {
    abstract fun auditLogDao(): AuditLogDao
}
