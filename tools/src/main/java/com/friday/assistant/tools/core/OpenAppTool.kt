package com.friday.assistant.tools.core

import android.content.Context
import android.content.Intent
import android.net.Uri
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
    @param:ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "open_app"
    override val description: String =
        "Open an installed Android app by name/package, open an http(s) URL, or run a Google web search in Chrome (with default browser fallback)."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "app_name" to stringProp("Spoken or display name of the app, e.g. Chrome, WhatsApp, Settings, Camera"),
            "package_name" to stringProp("Optional exact Android package name"),
            "search_query" to stringProp("Optional web search query (uses Chrome when available, otherwise default browser)"),
            "url" to stringProp("Optional http or https URL to open in Chrome or default browser")
        )
    )
    override val riskLevel: RiskLevel = RiskLevel.LOW
    override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 4_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val pm = context.packageManager
        val explicitPkg = args.str("package_name")?.trim()?.takeIf { it.isNotEmpty() }
        val appName = args.str("app_name")?.trim()?.takeIf { it.isNotEmpty() }
        val searchQuery = args.str("search_query")?.trim()?.takeIf { it.isNotEmpty() }
        val rawUrl = args.str("url")?.trim()?.takeIf { it.isNotEmpty() }

        if (searchQuery != null) {
            return executeBrowserSearch(
                searchQuery = searchQuery,
                explicitPkg = explicitPkg,
                appName = appName
            )
        }

        if (rawUrl != null) {
            val parsed = runCatching { Uri.parse(rawUrl) }.getOrNull()
            val scheme = parsed?.scheme?.lowercase()
            if (parsed == null || scheme !in setOf("http", "https") || parsed.host.isNullOrBlank()) {
                return ToolExecutionResult(
                    success = false,
                    outputJson = """{"success":false,"status":"UNSUPPORTED","error":"Only valid http/https URLs are supported"}""",
                    spokenSummary = "Only valid web URLs can be opened."
                )
            }
            val preferChrome = explicitPkg == CHROME_PACKAGE || appName?.contains("chrome", ignoreCase = true) == true
            val chromeIntent = if (preferChrome) {
                Intent(Intent.ACTION_VIEW, parsed).setPackage(CHROME_PACKAGE)
            } else {
                null
            }
            val fallbackIntent = Intent(Intent.ACTION_VIEW, parsed)
            return launchWithBrowserFallback(
                label = parsed.host ?: "webpage",
                primaryPackage = if (preferChrome) CHROME_PACKAGE else null,
                primaryIntent = chromeIntent,
                fallbackIntent = fallbackIntent,
                extraFields = mapOf("url" to parsed.toString())
            )
        }

        if (explicitPkg != null) {
            val launchIntent = pm.getLaunchIntentForPackage(explicitPkg)
            if (launchIntent != null) {
                return ActivityLaunchHelper.launch(
                    context = context,
                    label = appName ?: explicitPkg,
                    packageName = explicitPkg,
                    intent = launchIntent,
                    notificationId = 4202
                ).toToolResult()
            }
        }

        if (appName.isNullOrBlank()) {
            return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"status":"FAILED","error":"Missing app_name"}""",
                spokenSummary = "Which app should I open?"
            )
        }

        val query = appName.lowercase()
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
                    put("status", LaunchStatus.MISSING_APP.name)
                    put("error", "App '$appName' not found")
                }.toString(),
                spokenSummary = "I couldn't find an installed app named $appName."
            )

        val launchIntent = pm.getLaunchIntentForPackage(best.second)
            ?: return ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("status", LaunchStatus.UNSUPPORTED.name)
                    put("error", "No launch intent for ${best.second}")
                }.toString(),
                spokenSummary = "${best.first} cannot be launched directly."
            )

        return ActivityLaunchHelper.launch(
            context = context,
            label = best.first.ifBlank { appName },
            packageName = best.second,
            intent = launchIntent,
            notificationId = 4202
        ).toToolResult()
    }

    private fun executeBrowserSearch(
        searchQuery: String,
        explicitPkg: String?,
        appName: String?
    ): ToolExecutionResult {
        val uri = buildGoogleSearchUri(searchQuery)
        val requestedNonBrowser = explicitPkg != null && explicitPkg != CHROME_PACKAGE
        val requestedSpecificNonChromeName = appName != null &&
            !appName.equals("chrome", ignoreCase = true) &&
            !appName.equals("google chrome", ignoreCase = true) &&
            !appName.equals("browser", ignoreCase = true) &&
            !appName.equals("google", ignoreCase = true)
        if (requestedNonBrowser || requestedSpecificNonChromeName) {
            return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"status":"UNSUPPORTED","error":"Web search supports Chrome or default browser"}""",
                spokenSummary = "Web search is only supported in Chrome or your default browser."
            )
        }
        val chromeIntent = Intent(Intent.ACTION_VIEW, uri).setPackage(CHROME_PACKAGE)
        val fallbackIntent = Intent(Intent.ACTION_VIEW, uri)
        return launchWithBrowserFallback(
            label = "Chrome search for $searchQuery",
            primaryPackage = CHROME_PACKAGE,
            primaryIntent = chromeIntent,
            fallbackIntent = fallbackIntent,
            extraFields = mapOf("searchQuery" to searchQuery, "url" to uri.toString())
        )
    }

    private fun launchWithBrowserFallback(
        label: String,
        primaryPackage: String?,
        primaryIntent: Intent?,
        fallbackIntent: Intent,
        extraFields: Map<String, String>
    ): ToolExecutionResult {
        val usePrimary = primaryIntent != null && ActivityLaunchHelper.canResolve(context, primaryIntent)
        val chosenIntent = if (usePrimary) primaryIntent else fallbackIntent
        val chosenPkg = if (usePrimary) primaryPackage else null
        val fallbackUsed = primaryIntent != null && !usePrimary
        val effectiveLabel = if (fallbackUsed) label.replace("Chrome ", "Browser ") else label

        val outcome = ActivityLaunchHelper.launch(
            context = context,
            label = effectiveLabel,
            packageName = chosenPkg,
            intent = chosenIntent,
            notificationId = 4201,
            fallbackUsed = fallbackUsed
        )
        val mapped = if (outcome.status == LaunchStatus.DISPATCHED) {
            outcome.copy(message = "Opening $effectiveLabel.")
        } else {
            outcome
        }
        return mapped.toToolResult(extraFields)
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult {
        // An Activity handoff cannot confirm foreground visibility without Accessibility inspection;
        // surface the actual dispatch status rather than claiming verified completion.
        val isDispatched = result.success && result.outputJson.contains("\"DISPATCHED\"")
        return if (isDispatched) {
            ToolVerificationResult(verified = true, detail = "${result.spokenSummary} (handed off to OS)")
        } else {
            ToolVerificationResult(verified = false, detail = result.spokenSummary)
        }
    }

    private fun scoreMatch(query: String, label: String, pkg: String): Int = when {
        label == query || pkg == query -> 100
        label.startsWith(query) -> 80
        label.contains(query) -> 60
        pkg.endsWith(".$query") || pkg.contains(query) -> 40
        else -> 0
    }

    companion object {
        const val CHROME_PACKAGE = "com.android.chrome"

        fun buildGoogleSearchUri(query: String): Uri =
            Uri.Builder()
                .scheme("https")
                .authority("www.google.com")
                .path("/search")
                .appendQueryParameter("q", query.trim())
                .build()
    }
}
