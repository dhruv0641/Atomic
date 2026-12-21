package com.friday.assistant.memory

import androidx.room.withTransaction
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val settingsRepository: SettingsRepository,
    private val database: FridayDatabase? = null
) : MemoryStore {

    private val writeMutex = Mutex()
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
        val tokens = HybridMemoryRetriever.tokens(query)
        if (tokens.isEmpty() || limit <= 0) return emptyList()
        val now = System.currentTimeMillis()
        val candidates = linkedMapOf<Long, MemoryItem>()
        // Exact keys survive the candidate budget even in a large, old archive.
        memoryItemDao.findByKey(MemorySanitizer.normalizeKey(query, query))?.toDomain()?.let {
            candidates[it.id] = it
        }
        for (token in tokens) {
            memoryItemDao.retrievalCandidates(token, 64, now).forEach { candidates[it.id] = it.toDomain() }
        }
        memoryItemDao.retrievalCandidates("", 256, now).forEach { candidates[it.id] = it.toDomain() }
        val selected = HybridMemoryRetriever.rank(query, candidates.values.toList(), limit, now)
        // Settings may have changed while querying.
        val permitted = settingsRepository.withPrivacyWrite { current ->
            if (current.privateMode || !current.memoryEnabled) false
            else {
                if (selected.isNotEmpty()) memoryItemDao.markAccessed(selected.map { it.id }, System.currentTimeMillis())
                true
            }
        }
        return if (permitted) selected else emptyList()
    }

    override suspend fun indexDocument(sourceUri: String, pages: Map<Int, String>): MemoryWriteResult = writeMutex.withLock {
        settingsRepository.withPrivacyWrite { settings ->
            if (settings.privateMode || !settings.memoryEnabled)
                return@withPrivacyWrite MemoryWriteResult.Blocked("Document indexing is paused by memory/privacy settings.")
            if (!sourceUri.startsWith("content://") || sourceUri.length > 2048 || pages.isEmpty() ||
                pages.size > 20 || pages.keys.any { it !in 1..20 } ||
                pages.values.any { it.length > 48_000 } || pages.values.sumOf { it.length.toLong() } > 48_000)
                return@withPrivacyWrite MemoryWriteResult.Blocked("Document exceeds indexing limits.")
            val clean = pages.mapValues { MemorySanitizer.sanitize(it.value) }
            if (clean.values.any { it.blockedCredentialOnly })
                return@withPrivacyWrite MemoryWriteResult.Blocked("Credential-only document text cannot be indexed.")
            val nonEmpty = clean.filterValues { it.sanitizedText.isNotBlank() }
            if (nonEmpty.isEmpty()) return@withPrivacyWrite MemoryWriteResult.Blocked("No document text to index.")
            val sourceKey = java.security.MessageDigest.getInstance("SHA-256")
                .digest(sourceUri.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(32)
            val now = System.currentTimeMillis()
            val retention = settings.memoryRetentionDays.coerceIn(0, 365)
            suspend fun persist(): MemoryWriteResult {
                // Replace a complete document snapshot atomically, including removed pages.
                memoryItemDao.deleteDocumentSource(sourceUri)
                var saved: MemoryItem? = null
                for ((page, text) in nonEmpty.toSortedMap()) {
                    val key = "document_${sourceKey}_p_$page"
                    val conflict = memoryItemDao.findByKey(key)
                    check(conflict == null) { "Document key collision" }
                    val entity = MemoryItemEntity(category = MemoryCategory.DOCUMENT.name, key = key,
                        content = text.sanitizedText, source = MemorySource.ASSISTANT.name, pinned = false,
                        createdAtMs = now, updatedAtMs = now, lastAccessedAtMs = now,
                        sourceReference = sourceUri, confidence = 0.4, verificationStatus = "UNTRUSTED_DOCUMENT",
                        retentionPolicy = if (retention > 0) "EXPIRES" else "UNTIL_DELETED",
                        expiresAtMs = if (retention > 0) now + retention * 86_400_000L else null)
                    saved = entity.copy(id = memoryItemDao.upsert(entity)).toDomain()
                }
                return MemoryWriteResult.Saved(saved!!, false, clean.values.any { it.redacted })
            }
            val result = if (database != null) database.withTransaction { persist() } else persist()
            auditLogger.log(AuditEvent(category = "MEMORY", action = "INDEX_DOCUMENT",
                summary = "Indexed ${nonEmpty.size} local document page(s)", riskLevel = RiskLevel.LOW, outcome = "SUCCESS"))
            result
        }
    }

    override suspend fun findDocumentExcerpts(query: String, sourceUri: String?, limit: Int):
        List<com.friday.assistant.core.memory.DocumentExcerpt> {
        val settings = settingsRepository.settings.first()
        if (settings.privateMode || !settings.memoryEnabled || limit <= 0) return emptyList()
        val words = HybridMemoryRetriever.tokens(query)
        if (words.isEmpty()) return emptyList()
        val rows = memoryItemDao.documentCandidates(sourceUri, 256, System.currentTimeMillis())
        val result = rows.map { row ->
            row to words.count { row.content.contains(it, ignoreCase = true) }
        }.filter { it.second > 0 }.sortedByDescending { it.second }.take(limit.coerceAtMost(10))
            .mapNotNull { (row, _) ->
                val source = row.sourceReference ?: return@mapNotNull null
                val page = row.key.substringAfterLast("_p_", "").toIntOrNull() ?: return@mapNotNull null
                com.friday.assistant.core.memory.DocumentExcerpt(source, page, row.content)
            }
        val current = settingsRepository.settings.first()
        return if (current.privateMode || !current.memoryEnabled) emptyList() else result
    }

    override suspend fun saveFact(
        key: String,
        content: String,
        category: MemoryCategory,
        source: MemorySource,
        pinned: Boolean
    ): MemoryWriteResult = writeMutex.withLock {
        settingsRepository.withPrivacyWrite { settings ->
            if (settings.privateMode) {
                return@withPrivacyWrite MemoryWriteResult.Blocked("Private Mode is active — memory writes are paused.")
            }
            if (!settings.memoryEnabled && source != MemorySource.USER_MANUAL) {
                return@withPrivacyWrite MemoryWriteResult.Blocked("Long-term memory is turned off in Settings.")
            }

            val sanitizedContent = MemorySanitizer.sanitize(content)
            if (sanitizedContent.sanitizedText.isBlank()) {
                return@withPrivacyWrite MemoryWriteResult.Blocked("Memory content cannot be empty.")
            }
            if (sanitizedContent.blockedCredentialOnly) {
                return@withPrivacyWrite MemoryWriteResult.Blocked(
                    "Sensitive credentials (passwords, OTPs, card numbers, or API keys) cannot be stored in long-term memory."
                )
            }

            val preference = Regex("^(?:my\\s+)?preferred\\s+(.+?)\\s+is\\s+.+$", RegexOption.IGNORE_CASE)
                .find(sanitizedContent.sanitizedText)
            val resolvedKey = key.ifBlank { preference?.let { "preferred_" + it.groupValues[1].trim().replace(' ', '_') }.orEmpty() }
            val cleanKey = MemorySanitizer.normalizeKey(resolvedKey, sanitizedContent.sanitizedText)
            val now = System.currentTimeMillis()
            val existing = memoryItemDao.findByKey(cleanKey)
            val duplicate = memoryItemDao.findDuplicate(sanitizedContent.sanitizedText)
            if (existing == null && duplicate != null &&
                (duplicate.expiresAtMs == null || duplicate.expiresAtMs > now)) {
                return@withPrivacyWrite MemoryWriteResult.Saved(duplicate.toDomain(), true, sanitizedContent.redacted)
            }
            if (source == MemorySource.ASSISTANT && existing != null &&
                existing.content != sanitizedContent.sanitizedText) {
                return@withPrivacyWrite MemoryWriteResult.Blocked("A user correction is required to replace an existing fact.")
            }
            if (source == MemorySource.ASSISTANT && existing != null) {
                return@withPrivacyWrite MemoryWriteResult.Saved(existing.toDomain(), true, sanitizedContent.redacted)
            }
            val changed = existing != null && existing.content != sanitizedContent.sanitizedText
            val inferred = source == MemorySource.ASSISTANT
            if (inferred && !settings.memoryLearningEnabled) return@withPrivacyWrite MemoryWriteResult.Blocked("Suggested memory learning is disabled.")
            val retentionDays = if (inferred) 7 else settings.memoryRetentionDays.coerceIn(0, 365)

            val entity = MemoryItemEntity(
                id = existing?.id ?: 0L,
                category = category.name,
                key = cleanKey,
                content = sanitizedContent.sanitizedText,
                source = source.name,
                pinned = existing?.let { pinned || it.pinned } ?: pinned,
                createdAtMs = existing?.createdAtMs ?: now,
                updatedAtMs = now,
                lastAccessedAtMs = now,
                owner = existing?.owner ?: "local",
                sourceReference = existing?.sourceReference,
                confidence = if (inferred) 0.4 else 1.0,
                importance = existing?.importance ?: 0.5,
                sensitivity = existing?.sensitivity ?: "PRIVATE",
                retentionPolicy = existing?.retentionPolicy ?: if (retentionDays > 0) "EXPIRES" else "UNTIL_DELETED",
                expiresAtMs = existing?.expiresAtMs ?: if (retentionDays > 0) now + retentionDays * 86_400_000L else null,
                verificationStatus = if (inferred) "UNVERIFIED" else "USER_CONFIRMED",
                embeddingModelVersion = if (changed) null else existing?.embeddingModelVersion,
                synchronizationStatus = existing?.synchronizationStatus ?: "LOCAL_ONLY",
                deletionStatus = existing?.deletionStatus ?: "ACTIVE"
            )
            val rowId = memoryItemDao.upsert(entity)
            val savedItem = entity.copy(id = existing?.id ?: rowId).toDomain()

            auditLogger.log(
                AuditEvent(
                    category = "MEMORY",
                    action = if (existing != null) "UPDATE_MEMORY" else "SAVE_MEMORY",
                    summary = "Saved memory record (${source.label})",
                    riskLevel = RiskLevel.LOW,
                    outcome = if (sanitizedContent.redacted) "REDACTED_PII" else "SUCCESS"
                )
            )
            return@withPrivacyWrite MemoryWriteResult.Saved(
                item = savedItem,
                wasUpdated = existing != null,
                redactedPii = sanitizedContent.redacted
            )
        }
    }

    override suspend fun updateMemory(
        id: Long,
        category: MemoryCategory,
        key: String,
        content: String,
        pinned: Boolean
    ): MemoryWriteResult = writeMutex.withLock {
        settingsRepository.withPrivacyWrite { settings ->
            if (settings.privateMode) {
                return@withPrivacyWrite MemoryWriteResult.Blocked("Private Mode is active — memory edits are paused.")
            }
            val existing = memoryItemDao.findById(id)
                ?: return@withPrivacyWrite MemoryWriteResult.Blocked("Memory item #$id not found.")

            val sanitizedContent = MemorySanitizer.sanitize(content)
            if (sanitizedContent.sanitizedText.isBlank()) {
                return@withPrivacyWrite MemoryWriteResult.Blocked("Memory content cannot be empty.")
            }
            if (sanitizedContent.blockedCredentialOnly) {
                return@withPrivacyWrite MemoryWriteResult.Blocked(
                    "Sensitive credentials (passwords, OTPs, card numbers, or API keys) cannot be stored in long-term memory."
                )
            }

            val cleanKey = MemorySanitizer.normalizeKey(key, sanitizedContent.sanitizedText)
            val conflict = memoryItemDao.findByKey(cleanKey)?.takeIf { it.id != id }
            if (conflict != null) return@withPrivacyWrite MemoryWriteResult.Blocked("That key belongs to another memory. Edit that memory to correct it.")
            val finalKey = cleanKey
            val now = System.currentTimeMillis()
            val updatedEntity = existing.copy(
                category = category.name,
                key = finalKey,
                content = sanitizedContent.sanitizedText,
                pinned = pinned,
                updatedAtMs = now,
                source = MemorySource.USER_MANUAL.name,
                confidence = 1.0,
                verificationStatus = "USER_CONFIRMED",
                embeddingModelVersion = if (existing.content != sanitizedContent.sanitizedText) null else existing.embeddingModelVersion
            )
            memoryItemDao.upsert(updatedEntity)

            auditLogger.log(
                AuditEvent(
                    category = "MEMORY",
                    action = "EDIT_MEMORY",
                    summary = "Edited memory record #$id",
                    riskLevel = RiskLevel.LOW,
                    outcome = if (sanitizedContent.redacted) "REDACTED_PII" else "SUCCESS"
                )
            )
            return@withPrivacyWrite MemoryWriteResult.Saved(
                item = updatedEntity.toDomain(),
                wasUpdated = true,
                redactedPii = sanitizedContent.redacted
            )
        }
    }

    override suspend fun setPinned(id: Long, pinned: Boolean): Boolean = settingsRepository.withPrivacyWrite { settings ->
        if (settings.privateMode) return@withPrivacyWrite false
        return@withPrivacyWrite memoryItemDao.updatePinned(id, pinned, System.currentTimeMillis()) > 0
    }

    private suspend fun <T> deletionTransaction(block: suspend () -> T): T {
        val db = database
        return if (db == null) block() else db.withTransaction { block() }
    }

    private suspend fun removeSourceCopies(item: MemoryItemEntity) {
        historyDao.deleteMatching(item.content)
        historyDao.deleteMatching(item.key)
        // Legacy memory audits may contain keys. Remove those records in the same DB transaction.
        database?.openHelper?.writableDatabase?.execSQL(
            "DELETE FROM audit_logs WHERE instr(summary, ?) > 0 OR instr(summary, ?) > 0",
            arrayOf(item.key, item.content))
    }

    override suspend fun deleteMemory(id: Long): Boolean = writeMutex.withLock {
        val deleted = deletionTransaction {
            val item = memoryItemDao.findById(id) ?: return@deletionTransaction false
            removeSourceCopies(item)
            memoryItemDao.deleteById(id) > 0
        }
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

    override suspend fun deleteByQuery(query: String): Int = writeMutex.withLock {
        val clean = query.trim()
        if (clean.isEmpty()) return 0
        val count = deletionTransaction {
            val range = clean.takeIf { it.startsWith("date:") }?.split(':')
            val boundStart = range?.getOrNull(1)?.toLongOrNull()
            val boundEnd = range?.getOrNull(2)?.toLongOrNull()
            if (range != null && (range.size != 3 || boundStart == null || boundEnd == null ||
                    boundStart < 0 || boundEnd <= boundStart || boundEnd - boundStart > 2 * 86_400_000L)) return@deletionTransaction 0
            val yesterday = range != null || clean.equals("yesterday", true) || clean.equals("what I told you yesterday", true)
            val start = boundStart ?: java.time.LocalDate.now().minusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            val end = boundEnd ?: java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            val rows = memoryItemDao.getAll().filter {
                if (yesterday) it.createdAtMs >= start && it.createdAtMs < end
                else it.key.contains(clean, true) || it.content.contains(clean, true)
            }
            rows.forEach { removeSourceCopies(it); memoryItemDao.deleteById(it.id) }
            val historyCount = if (yesterday) historyDao.deleteBetween(start, end) else historyDao.deleteMatching(clean)
            rows.size + historyCount
        }
        if (count > 0 && !settingsRepository.settings.first().privateMode) {
            auditLogger.log(
                AuditEvent(
                    category = "MEMORY",
                    action = "DELETE_MEMORY_QUERY",
                    summary = "Deleted $count memory record(s) and matching history",
                    riskLevel = RiskLevel.HIGH,
                    outcome = "SUCCESS"
                )
            )
        }
        return count
    }

    override suspend fun wipeAllMemories() = writeMutex.withLock {
        deletionTransaction {
            memoryItemDao.getAll().forEach { removeSourceCopies(it) }
            memoryItemDao.deleteAll()
        }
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
    ): Boolean = settingsRepository.withPrivacyWrite { settings ->
        if (settings.privateMode) {
            return@withPrivacyWrite false
        }
        val clean = MemorySanitizer.sanitize(text).sanitizedText
        if (clean.isBlank()) return@withPrivacyWrite false

        historyDao.insert(
            ConversationHistoryEntity(
                sessionId = sessionId,
                isUser = isUser,
                text = clean,
                pathLabel = pathLabel,
                createdAtMs = System.currentTimeMillis()
            )
        )
        return@withPrivacyWrite true
    }

    override suspend fun clearHistory() {
        historyDao.deleteAll()
    }

    override suspend fun wipeAllData() = writeMutex.withLock {
        deletionTransaction {
            memoryItemDao.deleteAll()
            historyDao.deleteAll()
            auditLogger.clearAll()
        }
    }

    override suspend fun exportMemoriesJson(): String {
        val rows = if (settingsRepository.settings.first().privateMode) emptyList() else memoryItemDao.getAll()
        val items = rows.map { row ->
            val domain = row.toDomain()
            domain.copy(
                key = MemorySanitizer.sanitize(domain.key).sanitizedText,
                content = if (domain.sensitivity in setOf("PUBLIC", "PRIVATE"))
                    MemorySanitizer.sanitize(domain.content).sanitizedText else "[REDACTED_SENSITIVE]",
                owner = "local", sourceReference = null, embeddingModelVersion = null
            )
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
