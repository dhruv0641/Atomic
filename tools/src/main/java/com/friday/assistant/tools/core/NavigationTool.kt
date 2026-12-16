package com.friday.assistant.tools.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NavigationTool @Inject constructor(
    @ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "navigate_to"
    override val description: String = "Start turn-by-turn navigation or open map directions to a destination."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "destination" to stringProp("Address, place name, or coordinates to navigate to"),
            "mode" to stringProp("Optional mode: driving, walking, bicycling, transit", listOf("driving", "walking", "bicycling", "transit"))
        ),
        required = listOf("destination")
    )
    override val riskLevel: RiskLevel = RiskLevel.LOW
    override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 4_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val destination = args.str("destination")
            ?: return ToolExecutionResult(false, """{"success":false,"error":"Missing destination"}""", "Where would you like to navigate?")
        val modeCode = when (args.str("mode")?.lowercase()) {
            "walking" -> "w"
            "bicycling", "cycling" -> "b"
            "transit" -> "r"
            else -> "d"
        }

        val navUri = Uri.parse("google.navigation:q=${Uri.encode(destination)}&mode=$modeCode")
        val navIntent = Intent(Intent.ACTION_VIEW, navUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val fallbackGeoIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(destination)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val chosen = when {
            navIntent.resolveActivity(context.packageManager) != null -> navIntent
            fallbackGeoIntent.resolveActivity(context.packageManager) != null -> fallbackGeoIntent
            else -> return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"No maps or navigation app installed"}""",
                spokenSummary = "No maps app is installed to start navigation."
            )
        }

        return try {
            context.startActivity(chosen)
            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("destination", destination)
                }.toString(),
                spokenSummary = "Starting navigation to $destination."
            )
        } catch (t: Throwable) {
            SafeLog.e(TAG, "Navigation launch error", t)
            ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "Navigation error")
                }.toString(),
                spokenSummary = "Could not start navigation."
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    companion object {
        private const val TAG = "NavigationTool"
    }
}
