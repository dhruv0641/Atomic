package com.friday.assistant.tools.core

import com.friday.assistant.core.memory.MemoryStore
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolPreparationResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deletes saved memory entries. Tagged ActionCategory.DELETE + RiskLevel.HIGH so the
 * code-enforced ConfirmationPolicy gate always requires explicit user confirmation.
 */
@Singleton
class ForgetMemoryTool @Inject constructor(
    private val memoryStore: MemoryStore
) : FridayTool {

    override val name: String = "forget_memory"
    override val description: String =
        "Delete matching saved memories and their history copies, or forget yesterday using a date-bound preview. Use all to wipe saved memories. Requires explicit confirmation."

    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "query" to stringProp("Topic, key, yesterday, or all to forget saved memories")
        ),
        required = listOf("query")
    )

    override val riskLevel: RiskLevel = RiskLevel.HIGH
    override val actionCategory: ActionCategory = ActionCategory.DELETE
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 5_000L

    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
        val query = args.str("query")?.trim()
            ?: return ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "Specify what you want me to forget."
            )

        if (query.equals("yesterday", true) || query.equals("what I told you yesterday", true)) {
            val zone = java.time.ZoneId.systemDefault()
            val today = java.time.LocalDate.now(zone)
            val start = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val end = today.atStartOfDay(zone).toInstant().toEpochMilli()
            return ToolPreparationResult(
                readyToConfirmOrExecute = true,
                resolvedArgs = buildJsonObject { put("query", "date:$start:$end") },
                confirmationSummary = "Forget memories and history from ${today.minusDays(1)}",
                readBackPrompt = "Delete stored memories and conversation history from yesterday? Confirm to continue."
            )
        }
        val all = memoryStore.listAllMemories()
        if (all.isEmpty()) {
            return ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "There are no saved memories to forget."
            )
        }

        if (query.equals("all", ignoreCase = true) || query.equals("everything", ignoreCase = true)) {
            return ToolPreparationResult(
                readyToConfirmOrExecute = true,
                resolvedArgs = buildJsonObject { put("query", "all") },
                confirmationSummary = "Delete ALL ${all.size} saved memories",
                readBackPrompt = "Delete all ${all.size} saved memories? Say yes or tap Confirm."
            )
        }

        val matches = all.filter {
            it.key.contains(query, ignoreCase = true) ||
                it.content.contains(query, ignoreCase = true)
        }
        if (matches.isEmpty()) {
            return ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "No saved memories matched '$query'."
            )
        }

        val preview = matches.take(2).joinToString("; ") { it.content }
        return ToolPreparationResult(
            readyToConfirmOrExecute = true,
            resolvedArgs = buildJsonObject { put("query", query) },
            confirmationSummary = "Forget ${matches.size} memory item(s): $preview",
            readBackPrompt = "Forget ${matches.size} saved memory item(s) matching $query: $preview. Say yes or tap Confirm."
        )
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val query = args.str("query")?.trim().orEmpty()
        if (query.isEmpty()) {
            return ToolExecutionResult(false, """{"success":false,"error":"Missing query"}""", "Nothing forgotten.")
        }
        return if (query.equals("all", ignoreCase = true)) {
            memoryStore.wipeAllMemories()
            ToolExecutionResult(
                success = true,
                outputJson = """{"success":true,"wipedAll":true}""",
                spokenSummary = "Cleared all saved memories."
            )
        } else {
            val count = memoryStore.deleteByQuery(query)
            ToolExecutionResult(
                success = count > 0,
                outputJson = buildJsonObject {
                    put("success", count > 0)
                    put("deletedCount", count)
                }.toString(),
                spokenSummary = if (count > 0) {
                    "Removed matching memories and conversation history."
                } else {
                    "No matching memories found."
                }
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}
