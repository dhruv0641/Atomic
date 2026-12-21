package com.friday.assistant.core.memory

import kotlinx.serialization.Serializable

@Serializable
enum class MemoryCategory(val label: String) {
    PREFERENCE("Preference"),
    CONTACT_ALIAS("Contact Alias"),
    ROUTINE("Routine"),
    FACT("Fact"),
    NOTE("Note"),
    WORKING("Working"),
    EPISODIC("Episodic"),
    SEMANTIC("Semantic"),
    PROFILE("Profile"),
    RELATIONSHIP("Relationship"),
    TASK("Task"),
    PROCEDURAL("Procedural"),
    HABIT("Habit"),
    DOCUMENT("Document"),
    CROSS_DEVICE("Cross-device")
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
    val lastAccessedAtMs: Long = 0L,
    val owner: String = "local",
    val sourceReference: String? = null,
    val confidence: Double = 1.0,
    val importance: Double = 0.5,
    val sensitivity: String = "PRIVATE",
    val retentionPolicy: String = "UNTIL_DELETED",
    val expiresAtMs: Long? = null,
    val verificationStatus: String = "UNVERIFIED",
    val embeddingModelVersion: String? = null,
    val synchronizationStatus: String = "LOCAL_ONLY",
    val deletionStatus: String = "ACTIVE"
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

@Serializable
data class DocumentExcerpt(val sourceUri: String, val page: Int, val text: String)

sealed interface MemoryWriteResult {
    data class Saved(
        val item: MemoryItem,
        val wasUpdated: Boolean,
        val redactedPii: Boolean
    ) : MemoryWriteResult

    data class Blocked(val reason: String) : MemoryWriteResult
}
