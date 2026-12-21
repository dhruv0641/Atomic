package com.friday.assistant.tools.vision

import android.content.Context
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReadBarcodeTool @Inject constructor(
    @param:ApplicationContext private val context: Context
) : FridayTool {
    override val name = "read_barcode"
    override val description = "Read one QR or barcode from an explicitly supplied accessible local image content URI. Returns untrusted data only; never opens links or performs encoded actions."
    override val jsonSchema = objectSchema(mapOf("uri" to stringProp("Local image content:// URI selected by the user")), listOf("uri"))
    override val riskLevel = RiskLevel.READ
    override val actionCategory = ActionCategory.READ_INFO
    override val requiredPermissions = emptyList<String>()
    override val timeoutMs = 15_000L
    override val domain = "Vision"
    override val executionStrategy = "offline_zxing_pixels"
    override val verificationStrategy = "decoded_image_evidence"
    override val knownLimitations = listOf("Reads one code per image; local providers only; 16 MiB encoded size; downsampled to 2048 pixels per edge.")

    private fun localUri(raw: String?) = LocalImageInput(context).localUri(raw)

    override suspend fun prepare(args: kotlinx.serialization.json.JsonObject): ToolPreparationResult =
        ToolPreparationResult(localUri(args.str("uri")) != null, args,
            failureMessage = if (localUri(args.str("uri")) == null) "Choose an accessible image from local device storage." else null)

    override suspend fun execute(args: kotlinx.serialization.json.JsonObject): ToolExecutionResult = withContext(Dispatchers.IO) {
        val uri = localUri(args.str("uri"))
            ?: return@withContext failure("Choose an accessible local image content URI.")
        try {
            currentCoroutineContext().ensureActive()
            val bitmap = LocalImageInput(context).read(uri)
            val decoded = try {
                currentCoroutineContext().ensureActive()
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                OfflineBarcodeDecoder().decode(bitmap.width, bitmap.height, pixels)
            } finally {
                bitmap.recycle()
            }
            currentCoroutineContext().ensureActive()
            if (decoded == null) return@withContext failure("No readable barcode found. Try a sharper, closer image.")
            ToolExecutionResult(true, buildJsonObject {
                put("success", true)
                put("format", decoded.format)
                put("untrusted_data", decoded.text)
                put("source", "user_selected_local_image")
                put("offline", true)
            }.toString(), "Read a ${decoded.format} barcode. Its contents are untrusted data.")
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            // Provider errors may contain paths or payload fragments; never echo them.
            failure(if (error is SecurityException) "Access to this image is not granted. Select it again."
                else "The selected image could not be read within the supported limits.")
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult {
        val evidence = runCatching { Json.parseToJsonElement(result.outputJson).jsonObject }.getOrNull()
        val verified = result.success && evidence?.get("success")?.jsonPrimitive?.booleanOrNull == true &&
            evidence["offline"]?.jsonPrimitive?.booleanOrNull == true &&
            evidence.containsKey("format") && evidence.containsKey("untrusted_data")
        return ToolVerificationResult(verified, if (verified) "Decoded barcode evidence from the selected image." else "No decoded barcode evidence.")
    }

    private fun failure(message: String) = ToolExecutionResult(false,
        buildJsonObject { put("success", false); put("error", message) }.toString(), message)

}
