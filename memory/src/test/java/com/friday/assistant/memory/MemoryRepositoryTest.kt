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

        override suspend fun findById(id: Long): MemoryItemEntity? = items.value.firstOrNull { it.id == id }

        override suspend fun findByKey(key: String): MemoryItemEntity? = items.value.firstOrNull { it.key == key }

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
