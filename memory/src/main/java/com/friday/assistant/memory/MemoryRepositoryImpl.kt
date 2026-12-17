package com.friday.assistant.memory

import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.memory.ConversationHistoryEntry
import com.friday.assistant.core.memory.MemoryCategory
import com.friday.assistant.core.memory.MemoryItem
import com.friday.assistant.core.memory.MemorySanitizer
import com.friday.assistant.core.memory.MemorySource
import com.friday.assistant.core.memory.MemoryStore
import com.friday.assistant.core.memory.MemoryWriteResult
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.settings.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class MemoryExportEnvelope(
    val exportedAtMs: Long,
    val itemCount: Int,
    val items: List<MemoryItem>
)

@Singleton
class MemoryRepositoryImpl @Inject constructor(
    private val memoryItemDao: MemoryItemDao,
    private val historyDao: ConversationHistoryDao,
    private val auditLogger: AuditLogger,
    private val settingsRepository: SettingsRepository
) : MemoryStore {

    private val json = Json { prettyPrint = true }

    override fun observeAllMemories(): Flow<List<MemoryItem>> =
        memoryItemDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override fun searchMemories(query: String): Flow<List<MemoryItem>> {
        val clean = query.trim()
        return if (clean.isEmpty()) {
            observeAllMemories()
        } else {
            memoryItemDao.search(clean).map { rows -> rows.map { it.toDomain() } }
        }
    }

    override suspend fun listAllMemories(): List<MemoryItem> =
        memoryItemDao.getAll().map { it.toDomain() }

    override suspend fun getRelevantMemories(query: String, limit: Int): List<MemoryItem> {
        val settings = settingsRepository.settings.first()
        if (settings.privateMode || !settings.memoryEnabled) {
            return emptyList()
        }
        val all = memoryItemDao.getAll().map { it.toDomain() }
        if (all.isEmpty()) return emptyList()

        val tokens = query.lowercase()
            .split(Regex("\\W+"))
            .filter { it.length >= 2 }
            .toSet()

        val ranked = if (tokens.isEmpty()) {
            all
        } else {
            all.sortedByDescending { item ->
                val haystack = "${item.key} ${item.content} ${item.category.label}".lowercase()
                val matches = tokens.count { haystack.contains(it) }
                (matches * 100) + (if (item.pinned) 50 else 0)
            }
        }
        val selected = ranked.take(limit.coerceAtLeast(1))
        if (selected.isNotEmpty()) {
            memoryItemDao.markAccessed(selected.map { it.id }, System.currentTimeMillis())
        }
        return selected
    }

    override suspend fun saveFact(
        key: String,
        content: String,
        category: MemoryCategory,
        source: MemorySource,
        pinned: Boolean
    ): MemoryWriteResult {
        val settings = settingsRepository.settings.first()
        if (settings.privateMode) {
            return MemoryWriteResult.Blocked("Private Mode is active — memory writes are paused.")
        }
        if (!settings.memoryEnabled && source != MemorySource.USER_MANUAL) {
            return MemoryWriteResult.Blocked("Long-term memory is turned off in Settings.")
        }

        val sanitizedContent = MemorySanitizer.sanitize(content)
        if (sanitizedContent.sanitizedText.isBlank()) {
            return MemoryWriteResult.Blocked("Memory content cannot be empty.")
        }
        if (sanitizedContent.blockedCredentialOnly) {
            return MemoryWriteResult.Blocked(
                "Sensitive credentials (passwords, OTPs, card numbers, or API keys) cannot be stored in long-term memory."
            )
        }

        val cleanKey = MemorySanitizer.normalizeKey(key, sanitizedContent.sanitizedText)
        val now = System.currentTimeMillis()
        val existing = memoryItemDao.findByKey(cleanKey)

        val entity = MemoryItemEntity(
            id = existing?.id ?: 0L,
            category = category.name,
            key = cleanKey,
            content = sanitizedContent.sanitizedText,
            source = source.name,
            pinned = existing?.let { pinned || it.pinned } ?: pinned,
            createdAtMs = existing?.createdAtMs ?: now,
            updatedAtMs = now,
            lastAccessedAtMs = now
        )
        val rowId = memoryItemDao.upsert(entity)
        val savedItem = entity.copy(id = existing?.id ?: rowId).toDomain()

        auditLogger.log(
            AuditEvent(
                category = "MEMORY",
                action = if (existing != null) "UPDATE_MEMORY" else "SAVE_MEMORY",
                summary = "Saved ${category.label} '${cleanKey}' (${source.label})",
                riskLevel = RiskLevel.LOW,
                outcome = if (sanitizedContent.redacted) "REDACTED_PII" else "SUCCESS"
            )
        )
        return MemoryWriteResult.Saved(
            item = savedItem,
            wasUpdated = existing != null,
            redactedPii = sanitizedContent.redacted
        )
    }

    override suspend fun updateMemory(
        id: Long,
        category: MemoryCategory,
        key: String,
        content: String,
        pinned: Boolean
    ): MemoryWriteResult {
        val settings = settingsRepository.settings.first()
        if (settings.privateMode) {
            return MemoryWriteResult.Blocked("Private Mode is active — memory edits are paused.")
        }
        val existing = memoryItemDao.findById(id)
            ?: return MemoryWriteResult.Blocked("Memory item #$id not found.")

        val sanitizedContent = MemorySanitizer.sanitize(content)
        if (sanitizedContent.sanitizedText.isBlank()) {
            return MemoryWriteResult.Blocked("Memory content cannot be empty.")
        }
        if (sanitizedContent.blockedCredentialOnly) {
            return MemoryWriteResult.Blocked(
                "Sensitive credentials (passwords, OTPs, card numbers, or API keys) cannot be stored in long-term memory."
            )
        }

        val cleanKey = MemorySanitizer.normalizeKey(key, sanitizedContent.sanitizedText)
        val conflict = memoryItemDao.findByKey(cleanKey)?.takeIf { it.id != id }
        val finalKey = if (conflict != null) "${cleanKey}_${id}" else cleanKey
        val now = System.currentTimeMillis()
        val updatedEntity = existing.copy(
            category = category.name,
            key = finalKey,
            content = sanitizedContent.sanitizedText,
            pinned = pinned,
            updatedAtMs = now
        )
        memoryItemDao.upsert(updatedEntity)

        auditLogger.log(
            AuditEvent(
                category = "MEMORY",
                action = "EDIT_MEMORY",
                summary = "Edited ${category.label} '$finalKey'",
                riskLevel = RiskLevel.LOW,
                outcome = if (sanitizedContent.redacted) "REDACTED_PII" else "SUCCESS"
            )
        )
        return MemoryWriteResult.Saved(
            item = updatedEntity.toDomain(),
            wasUpdated = true,
            redactedPii = sanitizedContent.redacted
        )
    }

    override suspend fun setPinned(id: Long, pinned: Boolean): Boolean {
        val settings = settingsRepository.settings.first()
        if (settings.privateMode) return false
        return memoryItemDao.updatePinned(id, pinned, System.currentTimeMillis()) > 0
    }

    override suspend fun deleteMemory(id: Long): Boolean {
        val deleted = memoryItemDao.deleteById(id) > 0
        if (deleted && !settingsRepository.settings.first().privateMode) {
            auditLogger.log(
                AuditEvent(
                    category = "MEMORY",
                    action = "DELETE_MEMORY",
                    summary = "Deleted memory item #$id",
                    riskLevel = RiskLevel.HIGH,
                    outcome = "SUCCESS"
                )
            )
        }
        return deleted
    }

    override suspend fun deleteByQuery(query: String): Int {
        val clean = query.trim()
        if (clean.isEmpty()) return 0
        val count = memoryItemDao.deleteMatching(clean)
        if (count > 0 && !settingsRepository.settings.first().privateMode) {
            auditLogger.log(
                AuditEvent(
                    category = "MEMORY",
                    action = "DELETE_MEMORY_QUERY",
                    summary = "Deleted $count memory item(s) matching '$clean'",
                    riskLevel = RiskLevel.HIGH,
                    outcome = "SUCCESS"
                )
            )
        }
        return count
    }

    override suspend fun wipeAllMemories() {
        memoryItemDao.deleteAll()
        if (!settingsRepository.settings.first().privateMode) {
            auditLogger.log(
                AuditEvent(
                    category = "MEMORY",
                    action = "WIPE_MEMORIES",
                    summary = "Wiped all long-term memories",
                    riskLevel = RiskLevel.HIGH,
                    outcome = "SUCCESS"
                )
            )
        }
    }

    override fun observeHistory(limit: Int): Flow<List<ConversationHistoryEntry>> =
        historyDao.observeRecent(limit).map { rows -> rows.map { it.toDomain() } }

    override suspend fun saveHistoryTurn(
        sessionId: String,
        isUser: Boolean,
        text: String,
        pathLabel: String
    ): Boolean {
        val settings = settingsRepository.settings.first()
        if (settings.privateMode) {
            return false
        }
        val clean = MemorySanitizer.sanitize(text).sanitizedText
        if (clean.isBlank()) return false

        historyDao.insert(
            ConversationHistoryEntity(
                sessionId = sessionId,
                isUser = isUser,
                text = clean,
                pathLabel = pathLabel,
                createdAtMs = System.currentTimeMillis()
            )
        )
        return true
    }

    override suspend fun clearHistory() {
        historyDao.deleteAll()
    }

    override suspend fun wipeAllData() {
        memoryItemDao.deleteAll()
        historyDao.deleteAll()
        auditLogger.clearAll()
    }

    override suspend fun exportMemoriesJson(): String {
        val items = memoryItemDao.getAll().map { row ->
            val domain = row.toDomain()
            domain.copy(content = MemorySanitizer.sanitize(domain.content).sanitizedText)
        }
        return json.encodeToString(
            MemoryExportEnvelope(
                exportedAtMs = System.currentTimeMillis(),
                itemCount = items.size,
                items = items
            )
        )
    }
}
