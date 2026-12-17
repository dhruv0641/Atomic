package com.friday.assistant.tools.core

import com.friday.assistant.core.memory.MemoryCategory
import com.friday.assistant.core.memory.MemorySource
import com.friday.assistant.core.memory.MemoryStore
import com.friday.assistant.core.memory.MemoryWriteResult
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.bool
import com.friday.assistant.tools.boolProp
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject

class RememberFactTool @Inject constructor(
    private val memoryStore: MemoryStore
) : FridayTool {

    override val name: String = "remember_fact"
    override val description: String =
        "Save a personal fact, preference, contact nickname/alias, or routine to Friday's encrypted long-term memory. Blocked when Private Mode is enabled."

    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "content" to stringProp("The fact, preference, alias, or routine to remember"),
            "key" to stringProp("Short identifier key, e.g. 'coffee_order' or 'nickname_mom'"),
            "category" to stringProp(
                "Memory category",
                enumValues = listOf("preference", "contact_alias", "routine", "fact", "note")
            ),
            "pinned" to boolProp("Whether to pin this memory so it stays prioritized in context")
        ),
        required = listOf("content")
    )

    override val riskLevel: RiskLevel = RiskLevel.LOW
    override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 5_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val content = args.str("content")?.trim()
            ?: return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"Missing content"}""",
                spokenSummary = "Tell me what you want me to remember."
            )
        val key = args.str("key").orEmpty()
        val category = when (args.str("category")?.lowercase()) {
            "preference" -> MemoryCategory.PREFERENCE
            "contact_alias" -> MemoryCategory.CONTACT_ALIAS
            "routine" -> MemoryCategory.ROUTINE
            "note" -> MemoryCategory.NOTE
            else -> MemoryCategory.FACT
        }
        val pinned = args.bool("pinned") ?: false
        val source = if (args.str("source")?.lowercase() == "voice") {
            MemorySource.VOICE_COMMAND
        } else {
            MemorySource.ASSISTANT
        }

        return when (val result = memoryStore.saveFact(
            key = key,
            content = content,
            category = category,
            source = source,
            pinned = pinned
        )) {
            is MemoryWriteResult.Saved -> {
                val redactedNote = if (result.redactedPii) " (sensitive values redacted)" else ""
                ToolExecutionResult(
                    success = true,
                    outputJson = buildJsonObject {
                        put("success", true)
                        put("id", result.item.id)
                        put("key", result.item.key)
                        put("category", result.item.category.name)
                        put("wasUpdated", result.wasUpdated)
                        put("redactedPii", result.redactedPii)
                    }.toString(),
                    spokenSummary = if (result.wasUpdated) {
                        "Updated memory: ${result.item.content}$redactedNote"
                    } else {
                        "Remembered: ${result.item.content}$redactedNote"
                    }
                )
            }
            is MemoryWriteResult.Blocked -> ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("blocked", true)
                    put("reason", result.reason)
                }.toString(),
                spokenSummary = result.reason
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}
