package com.friday.assistant.memory

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.friday.assistant.core.memory.MemoryCategory
import com.friday.assistant.core.memory.MemorySource
import com.friday.assistant.core.memory.MemoryWriteResult
import com.friday.assistant.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MemoryRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeMemoryDao : MemoryItemDao {
        private val items = MutableStateFlow<List<MemoryItemEntity>>(emptyList())
        private var nextId = 1L

        override fun observeAll(): Flow<List<MemoryItemEntity>> =
            items.map { list -> list.sortedWith(compareByDescending<MemoryItemEntity> { it.pinned }.thenByDescending { it.updatedAtMs }) }

        override fun search(query: String): Flow<List<MemoryItemEntity>> =
            observeAll().map { list ->
                list.filter { it.key.contains(query, true) || it.content.contains(query, true) }
            }

        override suspend fun getAll(): List<MemoryItemEntity> = observeAll().first()

        override suspend fun retrievalCandidates(term: String, limit: Int, now: Long): List<MemoryItemEntity> =
            getAll().filter { HybridMemoryRetriever.eligible(it.toDomain(), now) &&
                (term.isEmpty() || it.key.contains(term, true) || it.content.contains(term, true)) }.take(limit)

        override suspend fun documentCandidates(sourceUri: String?, limit: Int, now: Long): List<MemoryItemEntity> =
            getAll().filter { it.category == "DOCUMENT" && (sourceUri == null || it.sourceReference == sourceUri) &&
                (it.expiresAtMs == null || it.expiresAtMs > now) }.take(limit)

        override suspend fun deleteDocumentSource(sourceUri: String): Int {
            val before = items.value.size
            items.value = items.value.filterNot { it.category == "DOCUMENT" && it.sourceReference == sourceUri }
            return before - items.value.size
        }

        override suspend fun findById(id: Long): MemoryItemEntity? = items.value.firstOrNull { it.id == id }

        override suspend fun findByKey(key: String): MemoryItemEntity? = items.value.firstOrNull { it.key == key }

        override suspend fun findDuplicate(content: String): MemoryItemEntity? =
            items.value.firstOrNull { it.category != "DOCUMENT" && it.content.trim().equals(content.trim(), true) && it.owner == "local" && it.deletionStatus == "ACTIVE" }

        override suspend fun upsert(entity: MemoryItemEntity): Long {
            val id = if (entity.id == 0L) nextId++ else entity.id
            val next = entity.copy(id = id)
            items.value = items.value.filterNot { it.id == id } + next
            return id
        }

        override suspend fun updatePinned(id: Long, pinned: Boolean, updatedAtMs: Long): Int {
            val existing = findById(id) ?: return 0
            upsert(existing.copy(pinned = pinned, updatedAtMs = updatedAtMs))
            return 1
        }

        override suspend fun markAccessed(ids: List<Long>, accessedAtMs: Long) {
            items.value = items.value.map { if (it.id in ids) it.copy(lastAccessedAtMs = accessedAtMs) else it }
        }

        override suspend fun deleteById(id: Long): Int {
            val before = items.value.size
            items.value = items.value.filterNot { it.id == id }
            return before - items.value.size
        }

        override suspend fun deleteMatching(query: String): Int {
            val before = items.value.size
            items.value = items.value.filterNot { it.key.contains(query, true) || it.content.contains(query, true) }
            return before - items.value.size
        }

        override suspend fun deleteAll() {
            items.value = emptyList()
        }
    }

    private class FakeHistoryDao : ConversationHistoryDao {
        private val rows = MutableStateFlow<List<ConversationHistoryEntity>>(emptyList())
        private var nextId = 1L

        override fun observeRecent(limit: Int): Flow<List<ConversationHistoryEntity>> =
            rows.map { it.sortedByDescending { e -> e.createdAtMs }.take(limit) }

        override suspend fun getRecent(limit: Int): List<ConversationHistoryEntity> = observeRecent(limit).first()

        override suspend fun insert(entity: ConversationHistoryEntity): Long {
            val id = nextId++
            rows.value = rows.value + entity.copy(id = id)
            return id
        }

        override suspend fun deleteMatching(text: String): Int {
            val before = rows.value.size
            rows.value = rows.value.filterNot { it.text.contains(text, true) }
            return before - rows.value.size
        }
        override suspend fun deleteBetween(start: Long, end: Long): Int {
            val before = rows.value.size
            rows.value = rows.value.filterNot { it.createdAtMs >= start && it.createdAtMs < end }
            return before - rows.value.size
        }
        override suspend fun deleteAll() {
            rows.value = emptyList()
        }
    }

    private class FakeAuditDao : AuditLogDao {
        val rows = MutableStateFlow<List<AuditLogEntity>>(emptyList())
        override fun observeRecent(limit: Int): Flow<List<AuditLogEntity>> = rows
        override suspend fun insert(entity: AuditLogEntity): Long {
            rows.value = rows.value + entity
            return rows.value.size.toLong()
        }
        override suspend fun deleteAll() {
            rows.value = emptyList()
        }
    }

    @Test
    fun `document snapshots stay out of fact recall and honor privacy deletion and replacement`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) {
                tempFolder.newFile("documents.preferences_pb")
            })
            val dao = FakeMemoryDao()
            val repo = MemoryRepositoryImpl(dao, FakeHistoryDao(), AuditLoggerImpl(FakeAuditDao()), settings)
            val source = "content://local/document"
            assertTrue(repo.indexDocument(source, mapOf(1 to "The blue budget is forty.", 2 to "Meeting starts at noon.")) is MemoryWriteResult.Saved)
            assertEquals(2, dao.getAll().size)
            assertEquals(1, repo.findDocumentExcerpts("budget", source, 5).single().page)
            val document = dao.getAll().first()
            dao.upsert(document.copy(confidence = 1.0, verificationStatus = "USER_CONFIRMED"))
            assertTrue(repo.getRelevantMemories("budget", 5).isEmpty())
            assertTrue(repo.indexDocument(source, mapOf(1 to "The revised budget is fifty.")) is MemoryWriteResult.Saved)
            assertEquals(1, dao.getAll().size)
            assertTrue(repo.findDocumentExcerpts("noon", source, 5).isEmpty())
            settings.update { it.copy(privateMode = true) }
            assertTrue(repo.indexDocument(source, mapOf(1 to "Blocked replacement")) is MemoryWriteResult.Blocked)
            assertTrue(repo.findDocumentExcerpts("budget", source, 5).isEmpty())
            settings.update { it.copy(privateMode = false) }
            val remaining = dao.getAll().single()
            assertTrue(repo.deleteMemory(remaining.id))
            assertTrue(repo.findDocumentExcerpts("budget", source, 5).isEmpty())
        } finally { scope.cancel() }
    }

    @Test
    fun `saving an existing key preserves ownership provenance and retention metadata`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) {
                tempFolder.newFile("metadata_settings.preferences_pb")
            })
            val dao = FakeMemoryDao()
            val original = MemoryItemEntity(
                id = 42, category = MemoryCategory.TASK.name, key = "pending_work",
                content = "Review document", source = MemorySource.USER_MANUAL.name,
                pinned = true, createdAtMs = 10, updatedAtMs = 20, lastAccessedAtMs = 30,
                owner = "owner-1", sourceReference = "task:17", confidence = 0.7,
                importance = 0.9, sensitivity = "SENSITIVE", retentionPolicy = "EXPIRES",
                expiresAtMs = 9000, verificationStatus = "UNVERIFIED",
                synchronizationStatus = "LOCAL_ONLY", deletionStatus = "ACTIVE"
            )
            dao.upsert(original)
            val repo = MemoryRepositoryImpl(dao, FakeHistoryDao(), AuditLoggerImpl(FakeAuditDao()), settings)
            val result = repo.saveFact("pending_work", "Review revised document", MemoryCategory.TASK)
            assertTrue(result is MemoryWriteResult.Saved)
            val saved = dao.findById(42)!!
            assertEquals(original, saved.copy(content = original.content,
                updatedAtMs = original.updatedAtMs, lastAccessedAtMs = original.lastAccessedAtMs,
                confidence = original.confidence, verificationStatus = original.verificationStatus))
            assertEquals("Review revised document", saved.content)
            assertEquals("task:17", repo.listAllMemories().single().sourceReference)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `duplicates corrections and inferred contradictions obey trust policy`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) {
                tempFolder.newFile("corrections.preferences_pb")
            })
            val dao = FakeMemoryDao()
            val repo = MemoryRepositoryImpl(dao, FakeHistoryDao(), AuditLoggerImpl(FakeAuditDao()), settings)
            val first = repo.saveFact("language", "I prefer Hindi") as MemoryWriteResult.Saved
            val duplicate = repo.saveFact("another_key", "I prefer Hindi") as MemoryWriteResult.Saved
            assertEquals(first.item.id, duplicate.item.id)
            assertEquals(1, dao.getAll().size)
            assertTrue(repo.saveFact("language", "I prefer French", source = MemorySource.ASSISTANT) is MemoryWriteResult.Blocked)
            val corrected = repo.saveFact("language", "I prefer Gujarati", source = MemorySource.VOICE_COMMAND) as MemoryWriteResult.Saved
            assertEquals(first.item.id, corrected.item.id)
            assertEquals("USER_CONFIRMED", corrected.item.verificationStatus)
            assertTrue(repo.getRelevantMemories("Hindi").isEmpty())
            assertEquals("I prefer Gujarati", repo.getRelevantMemories("Gujarati").single().content)
            val inferred = repo.saveFact("guess", "May like coffee", source = MemorySource.ASSISTANT) as MemoryWriteResult.Saved
            assertEquals(0.4, inferred.item.confidence, 0.0)
            assertTrue(inferred.item.expiresAtMs!! > System.currentTimeMillis())
            assertTrue(repo.getRelevantMemories("coffee").isEmpty())
        } finally { scope.cancel() }
    }

    @Test
    fun `forget removes source history and treats wildcards literally`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) {
                tempFolder.newFile("delete.preferences_pb")
            })
            val dao = FakeMemoryDao()
            val history = FakeHistoryDao()
            val repo = MemoryRepositoryImpl(dao, history, AuditLoggerImpl(FakeAuditDao()), settings)
            val saved = repo.saveFact("coffee", "Oat latte") as MemoryWriteResult.Saved
            repo.saveFact("language", "Gujarati")
            repo.saveHistoryTurn("s", true, "Remember Oat latte", "Local")
            repo.saveHistoryTurn("s", true, "Unrelated history", "Local")
            assertEquals(0, repo.deleteByQuery("%"))
            assertTrue(repo.deleteMemory(saved.item.id))
            assertEquals(listOf("Unrelated history"), history.getRecent(10).map { it.text })
            assertEquals("language", repo.listAllMemories().single().key)
            assertTrue(repo.getRelevantMemories("coffee").isEmpty())
        } finally { scope.cancel() }
    }

    @Test
    fun `retention learning and export preferences are enforced`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) {
                tempFolder.newFile("retention.preferences_pb")
            })
            val dao = FakeMemoryDao()
            val repo = MemoryRepositoryImpl(dao, FakeHistoryDao(), AuditLoggerImpl(FakeAuditDao()), settings)
            settings.update { it.copy(memoryRetentionDays = 30, memoryLearningEnabled = false) }
            assertTrue(repo.saveFact("inference", "Guessed fact", source = MemorySource.ASSISTANT) is MemoryWriteResult.Blocked)
            val saved = repo.saveFact("coffee", "Oat latte") as MemoryWriteResult.Saved
            assertEquals("EXPIRES", saved.item.retentionPolicy)
            assertTrue(saved.item.expiresAtMs!! > System.currentTimeMillis() + 29 * 86_400_000L)
            dao.upsert(dao.findById(saved.item.id)!!.copy(sensitivity = "SENSITIVE",
                sourceReference = "private-reference"))
            val exported = repo.exportMemoriesJson()
            assertFalse(exported.contains("Oat latte"))
            assertFalse(exported.contains("private-reference"))
            settings.update { it.copy(privateMode = true) }
            assertTrue(repo.exportMemoriesJson().contains("\"itemCount\": 0"))
        } finally { scope.cancel() }
    }

    @Test
    fun `private mode blocks all memory and history writes and pauses memory recall`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ds = PreferenceDataStoreFactory.create(scope = scope) {
            tempFolder.newFile("settings.preferences_pb")
        }
        val settingsRepo = SettingsRepository(ds)
        val memDao = FakeMemoryDao()
        val histDao = FakeHistoryDao()
        val auditDao = FakeAuditDao()
        val auditLogger = AuditLoggerImpl(auditDao) { settingsRepo.settings.first().privateMode }
        val repo = MemoryRepositoryImpl(memDao, histDao, auditLogger, settingsRepo)

        // Normal mode writes succeed
        val saved = repo.saveFact("coffee_order", "Oat milk flat white", MemoryCategory.PREFERENCE, MemorySource.USER_MANUAL, pinned = true)
        assertTrue(saved is MemoryWriteResult.Saved)
        assertTrue(repo.saveHistoryTurn("s1", true, "Hello Friday", "Cloud Path"))
        assertEquals(1, repo.listAllMemories().size)
        assertEquals(1, histDao.getRecent(10).size)

        // Enable Private Mode: zero writes allowed
        settingsRepo.update { it.copy(privateMode = true) }
        val blocked = repo.saveFact("secret_note", "Should not persist", MemoryCategory.NOTE, MemorySource.USER_MANUAL)
        assertTrue(blocked is MemoryWriteResult.Blocked)
        assertFalse(repo.saveHistoryTurn("s1", true, "Private question", "Cloud Path"))
        assertTrue(repo.getRelevantMemories("coffee", 5).isEmpty())
        assertEquals(1, repo.listAllMemories().size)
        assertEquals(1, histDao.getRecent(10).size)

        // Credential-only input blocked even when Private Mode is off
        settingsRepo.update { it.copy(privateMode = false) }
        val credBlocked = repo.saveFact("pwd", "password is SecretPassword123", MemoryCategory.NOTE)
        assertTrue(credBlocked is MemoryWriteResult.Blocked)

        scope.cancel()
    }
}
