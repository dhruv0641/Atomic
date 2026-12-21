package com.friday.assistant.core.memory

import kotlinx.coroutines.flow.Flow

interface MemoryStore {
    fun observeAllMemories(): Flow<List<MemoryItem>>
    fun searchMemories(query: String): Flow<List<MemoryItem>>
    suspend fun listAllMemories(): List<MemoryItem>

    /** Explicit document indexing only; excerpts remain untrusted and separate from personal facts. */
    suspend fun indexDocument(sourceUri: String, pages: Map<Int, String>): MemoryWriteResult =
        MemoryWriteResult.Blocked("Document indexing is unavailable.")

    suspend fun findDocumentExcerpts(query: String, sourceUri: String? = null, limit: Int = 5): List<DocumentExcerpt> =
        emptyList()

    suspend fun getRelevantMemories(query: String, limit: Int = 10): List<MemoryItem>

    suspend fun saveFact(
        key: String,
        content: String,
        category: MemoryCategory = MemoryCategory.FACT,
        source: MemorySource = MemorySource.USER_MANUAL,
        pinned: Boolean = false
    ): MemoryWriteResult

    suspend fun updateMemory(
        id: Long,
        category: MemoryCategory,
        key: String,
        content: String,
        pinned: Boolean
    ): MemoryWriteResult

    suspend fun setPinned(id: Long, pinned: Boolean): Boolean
    suspend fun deleteMemory(id: Long): Boolean
    suspend fun deleteByQuery(query: String): Int
    suspend fun wipeAllMemories()

    fun observeHistory(limit: Int = 200): Flow<List<ConversationHistoryEntry>>
    suspend fun saveHistoryTurn(
        sessionId: String,
        isUser: Boolean,
        text: String,
        pathLabel: String = ""
    ): Boolean

    suspend fun clearHistory()
    suspend fun wipeAllData()
    suspend fun exportMemoriesJson(): String
}
