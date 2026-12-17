package com.friday.assistant.core.memory

import kotlinx.serialization.Serializable

@Serializable
enum class MemoryCategory(val label: String) {
    PREFERENCE("Preference"),
    CONTACT_ALIAS("Contact Alias"),
    ROUTINE("Routine"),
    FACT("Fact"),
    NOTE("Note")
}

@Serializable
enum class MemorySource(val label: String) {
    USER_MANUAL("Manual"),
    VOICE_COMMAND("Voice"),
    ASSISTANT("Assistant")
}

@Serializable
data class MemoryItem(
    val id: Long = 0L,
    val category: MemoryCategory = MemoryCategory.FACT,
    val key: String,
    val content: String,
    val source: MemorySource = MemorySource.USER_MANUAL,
    val pinned: Boolean = false,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val lastAccessedAtMs: Long = 0L
)

@Serializable
data class ConversationHistoryEntry(
    val id: Long = 0L,
    val sessionId: String,
    val isUser: Boolean,
    val text: String,
    val pathLabel: String = "",
    val createdAtMs: Long = 0L
)

sealed interface MemoryWriteResult {
    data class Saved(
        val item: MemoryItem,
        val wasUpdated: Boolean,
        val redactedPii: Boolean
    ) : MemoryWriteResult

    data class Blocked(val reason: String) : MemoryWriteResult
}
