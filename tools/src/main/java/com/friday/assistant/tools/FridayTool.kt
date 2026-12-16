package com.friday.assistant.tools

import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import kotlinx.serialization.json.JsonObject

data class ToolExecutionResult(
    val success: Boolean,
    val outputJson: String,
    val spokenSummary: String
)

data class ToolVerificationResult(
    val verified: Boolean,
    val detail: String
)

interface FridayTool {
    val name: String
    val description: String
    val jsonSchema: JsonObject
    val riskLevel: RiskLevel
    val actionCategory: ActionCategory
    val requiredPermissions: List<String>
    val timeoutMs: Long

    suspend fun execute(args: JsonObject): ToolExecutionResult
    suspend fun verify(result: ToolExecutionResult): ToolVerificationResult
}
