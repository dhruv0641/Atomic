package com.friday.assistant.memory

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.friday.assistant.core.memory.MemoryCategory
import com.friday.assistant.core.memory.MemoryItem
import com.friday.assistant.core.memory.MemorySource

@Entity(
    tableName = "memory_items",
    indices = [Index(value = ["key"], unique = true)]
)
data class MemoryItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val category: String,
    val key: String,
    val content: String,
    val source: String,
    val pinned: Boolean,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val lastAccessedAtMs: Long,
    @ColumnInfo(defaultValue = "'local'") val owner: String = "local",
    @ColumnInfo(defaultValue = "NULL") val sourceReference: String? = null,
    @ColumnInfo(defaultValue = "1.0") val confidence: Double = 1.0,
    @ColumnInfo(defaultValue = "0.5") val importance: Double = 0.5,
    @ColumnInfo(defaultValue = "'PRIVATE'") val sensitivity: String = "PRIVATE",
    @ColumnInfo(defaultValue = "'UNTIL_DELETED'") val retentionPolicy: String = "UNTIL_DELETED",
    @ColumnInfo(defaultValue = "NULL") val expiresAtMs: Long? = null,
    @ColumnInfo(defaultValue = "'UNVERIFIED'") val verificationStatus: String = "UNVERIFIED",
    @ColumnInfo(defaultValue = "NULL") val embeddingModelVersion: String? = null,
    @ColumnInfo(defaultValue = "'LOCAL_ONLY'") val synchronizationStatus: String = "LOCAL_ONLY",
    @ColumnInfo(defaultValue = "'ACTIVE'") val deletionStatus: String = "ACTIVE"
) {
    fun toDomain(): MemoryItem = MemoryItem(
        id = id,
        category = runCatching { MemoryCategory.valueOf(category) }.getOrDefault(MemoryCategory.FACT),
        key = key,
        content = content,
        source = runCatching { MemorySource.valueOf(source) }.getOrDefault(MemorySource.USER_MANUAL),
        pinned = pinned,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
        lastAccessedAtMs = lastAccessedAtMs,
        owner = owner,
        sourceReference = sourceReference,
        confidence = confidence,
        importance = importance,
        sensitivity = sensitivity,
        retentionPolicy = retentionPolicy,
        expiresAtMs = expiresAtMs,
        verificationStatus = verificationStatus,
        embeddingModelVersion = embeddingModelVersion,
        synchronizationStatus = synchronizationStatus,
        deletionStatus = deletionStatus
    )
}
