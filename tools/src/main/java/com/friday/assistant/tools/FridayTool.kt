package com.friday.assistant.tools

import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import kotlinx.serialization.json.JsonObject

data class ToolCandidate(
    val id: String,
    val displayTitle: String,
    val subtitle: String,
    val patchedArgs: JsonObject
)

data class ToolPreparationResult(
    val readyToConfirmOrExecute: Boolean,
    val resolvedArgs: JsonObject,
    val confirmationSummary: String? = null,
    val readBackPrompt: String? = null,
    val candidates: List<ToolCandidate> = emptyList(),
    val failureMessage: String? = null,
    val forceConfirmation: Boolean = false
)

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

    /**
     * Resolves entity references (e.g. contacts), checks disambiguation, and prepares exact
     * read-back text before ConfirmationPolicy or [execute] runs.
     */
    suspend fun prepare(args: JsonObject): ToolPreparationResult =
        ToolPreparationResult(
            readyToConfirmOrExecute = true,
            resolvedArgs = args
        )

    suspend fun execute(args: JsonObject): ToolExecutionResult
    suspend fun verify(result: ToolExecutionResult): ToolVerificationResult
}
