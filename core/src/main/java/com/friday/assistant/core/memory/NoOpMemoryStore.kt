package com.friday.assistant.core.memory

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

object NoOpMemoryStore : MemoryStore {
    override fun observeAllMemories(): Flow<List<MemoryItem>> = flowOf(emptyList())
    override fun searchMemories(query: String): Flow<List<MemoryItem>> = flowOf(emptyList())
    override suspend fun listAllMemories(): List<MemoryItem> = emptyList()
    override suspend fun getRelevantMemories(query: String, limit: Int): List<MemoryItem> = emptyList()
    override suspend fun saveFact(
        key: String,
        content: String,
        category: MemoryCategory,
        source: MemorySource,
        pinned: Boolean
    ): MemoryWriteResult = MemoryWriteResult.Blocked("Memory store not configured")
    override suspend fun updateMemory(
        id: Long,
        category: MemoryCategory,
        key: String,
        content: String,
        pinned: Boolean
    ): MemoryWriteResult = MemoryWriteResult.Blocked("Memory store not configured")
    override suspend fun setPinned(id: Long, pinned: Boolean): Boolean = false
    override suspend fun deleteMemory(id: Long): Boolean = false
    override suspend fun deleteByQuery(query: String): Int = 0
    override suspend fun wipeAllMemories() = Unit
    override fun observeHistory(limit: Int): Flow<List<ConversationHistoryEntry>> = flowOf(emptyList())
    override suspend fun saveHistoryTurn(
        sessionId: String,
        isUser: Boolean,
        text: String,
        pathLabel: String
    ): Boolean = false
    override suspend fun clearHistory() = Unit
    override suspend fun wipeAllData() = Unit
    override suspend fun exportMemoriesJson(): String = "{}"
}
