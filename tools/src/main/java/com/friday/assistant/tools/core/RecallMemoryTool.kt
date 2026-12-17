package com.friday.assistant.tools.core

import com.friday.assistant.core.memory.MemoryStore
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.int
import com.friday.assistant.tools.intProp
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject

class RecallMemoryTool @Inject constructor(
    private val memoryStore: MemoryStore
) : FridayTool {

    override val name: String = "recall_memory"
    override val description: String =
        "Search or list relevant facts, preferences, contact aliases, and routines stored in Friday's encrypted memory."

    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "query" to stringProp("Search topic or keyword; omit or leave blank to list top saved memories"),
            "limit" to intProp("Maximum number of memory items to return (default 8)")
        )
    )

    override val riskLevel: RiskLevel = RiskLevel.READ
    override val actionCategory: ActionCategory = ActionCategory.READ_INFO
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 5_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val query = args.str("query").orEmpty()
        val limit = (args.int("limit") ?: 8).coerceIn(1, 25)
        val items = memoryStore.getRelevantMemories(query = query, limit = limit)

        if (items.isEmpty()) {
            val emptyMsg = if (query.isBlank()) {
                "No saved memories are currently available."
            } else {
                "I don't have any saved memory matching '$query'."
            }
            return ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("count", 0)
                    put("items", buildJsonArray { })
                }.toString(),
                spokenSummary = emptyMsg
            )
        }

        val itemsArray = buildJsonArray {
            items.forEach { item ->
                add(
                    buildJsonObject {
                        put("id", item.id)
                        put("category", item.category.label)
                        put("key", item.key)
                        put("content", item.content)
                        put("pinned", item.pinned)
                    }
                )
            }
        }
        val summaryLines = items.take(3).joinToString("; ") { it.content }
        val spoken = if (items.size <= 3) {
            "Here is what I remember: $summaryLines"
        } else {
            "Found ${items.size} saved memories, including: $summaryLines"
        }

        return ToolExecutionResult(
            success = true,
            outputJson = buildJsonObject {
                put("success", true)
                put("count", items.size)
                put("items", itemsArray)
            }.toString(),
            spokenSummary = spoken
        )
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}
