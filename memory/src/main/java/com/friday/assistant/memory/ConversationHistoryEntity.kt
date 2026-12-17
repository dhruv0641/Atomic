package com.friday.assistant.memory

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.friday.assistant.core.memory.ConversationHistoryEntry

@Entity(
    tableName = "conversation_history",
    indices = [Index(value = ["createdAtMs"])]
)
data class ConversationHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val sessionId: String,
    val isUser: Boolean,
    val text: String,
    val pathLabel: String,
    val createdAtMs: Long
) {
    fun toDomain(): ConversationHistoryEntry = ConversationHistoryEntry(
        id = id,
        sessionId = sessionId,
        isUser = isUser,
        text = text,
        pathLabel = pathLabel,
        createdAtMs = createdAtMs
    )
}
