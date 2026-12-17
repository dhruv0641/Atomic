package com.friday.assistant.memory

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationHistoryDao {

    @Query("SELECT * FROM conversation_history ORDER BY createdAtMs DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<ConversationHistoryEntity>>

    @Query("SELECT * FROM conversation_history ORDER BY createdAtMs DESC, id DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<ConversationHistoryEntity>

    @Insert
    suspend fun insert(entity: ConversationHistoryEntity): Long

    @Query("DELETE FROM conversation_history")
    suspend fun deleteAll()
}
