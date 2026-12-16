package com.friday.assistant.tools.core

import android.content.Context
import android.content.Intent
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
class OpenAppTool @Inject constructor(
    @ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "open_app"
    override val description: String = "Open an installed Android app by name or package name."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "app_name" to stringProp("Spoken or display name of the app, e.g. WhatsApp, Settings, Camera"),
            "package_name" to stringProp("Optional exact Android package name")
        )
    )
    override val riskLevel: RiskLevel = RiskLevel.LOW
    override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 4_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val pm = context.packageManager
        val explicitPkg = args.str("package_name")
        val appName = args.str("app_name")

        if (explicitPkg != null) {
            val launchIntent = pm.getLaunchIntentForPackage(explicitPkg)
            if (launchIntent != null) {
                return launchResolved(explicitPkg, explicitPkg, launchIntent)
            }
        }

        if (appName.isNullOrBlank()) {
            return ToolExecutionResult(false, """{"success":false,"error":"Missing app_name"}""", "Which app should I open?")
        }

        val query = appName.trim().lowercase()
        val mainIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val activities = pm.queryIntentActivities(mainIntent, 0)
        val candidates = activities.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
            Triple(label, pkg, scoreMatch(query, label.lowercase(), pkg.lowercase()))
        }.filter { it.third > 0 }
            .sortedByDescending { it.third }

        val best = candidates.firstOrNull()
            ?: return ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", "App '$appName' not found")
                }.toString(),
                spokenSummary = "I couldn't find an installed app named $appName."
            )

        val launchIntent = pm.getLaunchIntentForPackage(best.second)
            ?: return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"No launch intent for ${best.second}"}""",
                spokenSummary = "${best.first} cannot be launched directly."
            )

        return launchResolved(best.first.ifBlank { appName }, best.second, launchIntent)
    }

    private fun launchResolved(label: String, packageName: String, launchIntent: Intent): ToolExecutionResult {
        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("appName", label)
                    put("packageName", packageName)
                }.toString(),
                spokenSummary = "Opening $label."
            )
        } catch (t: Throwable) {
            SafeLog.e(TAG, "Failed to launch $packageName", t)
            ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "Launch error")
                }.toString(),
                spokenSummary = "Could not open $label."
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    private fun scoreMatch(query: String, label: String, pkg: String): Int = when {
        label == query || pkg == query -> 100
        label.startsWith(query) -> 80
        label.contains(query) -> 60
        pkg.endsWith(".$query") || pkg.contains(query) -> 40
        else -> 0
    }

    companion object {
        private const val TAG = "OpenAppTool"
    }
}
