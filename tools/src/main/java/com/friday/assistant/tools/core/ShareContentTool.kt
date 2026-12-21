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
class ShareContentTool @Inject constructor(
    @param:ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "share_content"
    override val description: String = "Open the Android Sharesheet chooser to share text or a content:// file URI with another app."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "text" to stringProp("Text or note to share"),
            "subject" to stringProp("Optional subject/title"),
            "uri" to stringProp("Optional content:// URI to attach/share"),
            "mime_type" to stringProp("Optional MIME type (default text/plain or */* when uri provided)")
        )
    )
    override val riskLevel: RiskLevel = RiskLevel.LOW
    override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions: List<String> = emptyList()
    override val executionStrategy: String = "android_sharesheet_chooser"
    override val verificationStrategy: String = "chooser_handoff"
    override val timeoutMs: Long = 5_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val text = args.str("text")
        val subject = args.str("subject")
        val uriRaw = args.str("uri")
        val mime = args.str("mime_type")

        if (text.isNullOrBlank() && uriRaw.isNullOrBlank()) {
            return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"Nothing provided to share"}""",
                spokenSummary = "Tell me what text or file you would like to share."
            )
        }

        val streamUri = uriRaw?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
        if (streamUri != null && streamUri.scheme != "content") {
            return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"Only content:// URIs are safe to share"}""",
                spokenSummary = "Only safe Android content URIs can be shared."
            )
        }

        return try {
            val baseIntent = Intent(Intent.ACTION_SEND).apply {
                type = mime ?: if (streamUri != null) (context.contentResolver.getType(streamUri) ?: "*/*") else "text/plain"
                if (!subject.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
                if (!text.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, text)
                if (streamUri != null) {
                    putExtra(Intent.EXTRA_STREAM, streamUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            val chooser = Intent.createChooser(baseIntent, subject ?: "Share via Friday").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (streamUri != null) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val outcome = ActivityLaunchHelper.launch(
                context = context,
                label = "share sheet",
                packageName = null,
                intent = chooser,
                notificationId = 4210
            )
            if (outcome.succeeded) {
                ToolExecutionResult(
                    success = true,
                    outputJson = buildJsonObject {
                        put("success", true)
                        put("status", outcome.status.name)
                        put("openedChooser", true)
                        if (streamUri != null) put("uri", streamUri.toString())
                    }.toString(),
                    spokenSummary = "Opened the Android share sheet. Choose an app to send."
                )
            } else {
                outcome.toToolResult()
            }
        } catch (t: Throwable) {
            SafeLog.w(TAG, "Sharesheet failed: ${t.message}")
            ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "Sharesheet failed")
                }.toString(),
                spokenSummary = "Could not open the share sheet."
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    companion object {
        private const val TAG = "ShareContentTool"
    }
}
