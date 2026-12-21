package com.friday.assistant.memory

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface AutomationDao {
    @Query("SELECT * FROM automation_rules ORDER BY updatedAtMs DESC, id LIMIT 100")
    fun observeRules(): Flow<List<AutomationRuleEntity>>

    @Query("SELECT * FROM automation_rules WHERE id = :id LIMIT 1")
    suspend fun findRule(id: String): AutomationRuleEntity?

    @Query("SELECT COUNT(*) FROM automation_rules")
    suspend fun countRules(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRule(rule: AutomationRuleEntity)

    @Update
    suspend fun updateRule(rule: AutomationRuleEntity): Int

    @Query("UPDATE automation_rules SET enabled = :enabled, revision = revision + 1, updatedAtMs = :now WHERE id = :id AND instanceId = :instanceId AND revision = :revision")
    suspend fun setEnabled(id: String, instanceId: String, revision: Long, enabled: Boolean, now: Long): Int

    @Query("DELETE FROM automation_rules WHERE id = :id AND instanceId = :instanceId AND revision = :revision")
    suspend fun deleteRule(id: String, instanceId: String, revision: Long): Int

    @Query("""UPDATE automation_rules SET executionCount = executionCount + 1, lastExecutionAtMs = :now
        WHERE id = :id AND instanceId = :instanceId AND revision = :revision AND enabled = 1 AND executionCount < maxExecutions AND createdAtMs <= :now
        AND (expiresAtMs IS NULL OR expiresAtMs > :now)
        AND (lastExecutionAtMs IS NULL OR (lastExecutionAtMs <= :now AND :now - lastExecutionAtMs >= cooldownMs))""")
    suspend fun claimExecution(id: String, instanceId: String, revision: Long, now: Long): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRun(run: AutomationRunEntity): Long

    @Query("SELECT * FROM automation_runs WHERE ruleId = :ruleId AND occurrenceKey = :key LIMIT 1")
    suspend fun findOccurrence(ruleId: String, key: String): AutomationRunEntity?

    @Query("SELECT * FROM automation_runs WHERE id = :id LIMIT 1")
    suspend fun findRun(id: Long): AutomationRunEntity?

    @Query("SELECT * FROM automation_runs WHERE (:ruleId IS NULL OR ruleId = :ruleId) ORDER BY startedAtMs DESC, id DESC LIMIT :limit")
    suspend fun recentRuns(ruleId: String?, limit: Int): List<AutomationRunEntity>

    @Query("UPDATE automation_runs SET status = :status, completedAtMs = :now, reasonCode = :reason WHERE id = :id AND status IN ('RUNNING', 'NEEDS_USER')")
    suspend fun finishRun(id: Long, status: String, reason: String?, now: Long?): Int
}
