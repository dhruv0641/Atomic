package com.friday.assistant.memory

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoryItemDao {

    @Query("SELECT * FROM memory_items ORDER BY pinned DESC, updatedAtMs DESC, id DESC")
    fun observeAll(): Flow<List<MemoryItemEntity>>

    @Query(
        """
        SELECT * FROM memory_items
        WHERE `key` LIKE '%' || :query || '%'
           OR content LIKE '%' || :query || '%'
           OR category LIKE '%' || :query || '%'
        ORDER BY pinned DESC, updatedAtMs DESC, id DESC
        """
    )
    fun search(query: String): Flow<List<MemoryItemEntity>>

    @Query("SELECT * FROM memory_items ORDER BY pinned DESC, updatedAtMs DESC, id DESC")
    suspend fun getAll(): List<MemoryItemEntity>

    @Query("SELECT * FROM memory_items WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): MemoryItemEntity?

    @Query("SELECT * FROM memory_items WHERE `key` = :key LIMIT 1")
    suspend fun findByKey(key: String): MemoryItemEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MemoryItemEntity): Long

    @Query("UPDATE memory_items SET pinned = :pinned, updatedAtMs = :updatedAtMs WHERE id = :id")
    suspend fun updatePinned(id: Long, pinned: Boolean, updatedAtMs: Long): Int

    @Query("UPDATE memory_items SET lastAccessedAtMs = :accessedAtMs WHERE id IN (:ids)")
    suspend fun markAccessed(ids: List<Long>, accessedAtMs: Long)

    @Query("DELETE FROM memory_items WHERE id = :id")
    suspend fun deleteById(id: Long): Int

    @Query(
        """
        DELETE FROM memory_items
        WHERE `key` LIKE '%' || :query || '%'
           OR content LIKE '%' || :query || '%'
        """
    )
    suspend fun deleteMatching(query: String): Int

    @Query("DELETE FROM memory_items")
    suspend fun deleteAll()
}
