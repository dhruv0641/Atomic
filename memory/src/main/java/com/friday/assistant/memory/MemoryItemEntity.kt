package com.friday.assistant.memory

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
    val lastAccessedAtMs: Long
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
        lastAccessedAtMs = lastAccessedAtMs
    )
}
