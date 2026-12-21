package com.friday.assistant.memory

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "automation_rules", indices = [Index(value = ["enabled", "triggerKind"]), Index(value = ["updatedAtMs"])])
data class AutomationRuleEntity(
    @PrimaryKey val id: String,
    val instanceId: String,
    val payload: String,
    val triggerKind: String,
    @ColumnInfo(defaultValue = "1") val schemaVersion: Int,
    val revision: Long,
    @ColumnInfo(defaultValue = "0") val enabled: Boolean,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    @ColumnInfo(defaultValue = "0") val executionCount: Int,
    val maxExecutions: Int,
    val cooldownMs: Long,
    @ColumnInfo(defaultValue = "NULL") val expiresAtMs: Long?,
    @ColumnInfo(defaultValue = "NULL") val lastExecutionAtMs: Long?
)

@Entity(tableName = "automation_runs", foreignKeys = [
    ForeignKey(entity = AutomationRuleEntity::class, parentColumns = ["id"], childColumns = ["ruleId"],
        onDelete = ForeignKey.CASCADE)
], indices = [Index(value = ["ruleId", "occurrenceKey"], unique = true), Index(value = ["startedAtMs"])])
data class AutomationRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ruleId: String,
    val ruleRevision: Long,
    val occurrenceKey: String,
    val startedAtMs: Long,
    @ColumnInfo(defaultValue = "NULL") val completedAtMs: Long?,
    val status: String,
    @ColumnInfo(defaultValue = "NULL") val reasonCode: String?
)
