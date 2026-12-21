package com.friday.assistant.ui.vision

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.settings.ThemeMode
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolRegistry
import com.friday.assistant.tools.vision.LocalImageInput
import com.friday.assistant.tools.vision.OfflineBarcodeDecoder
import com.friday.assistant.tools.vision.OfflineOcrEngine
import com.friday.assistant.tools.vision.VisualRedactor
import com.friday.assistant.tools.vision.RedactedVisualDraft
import com.friday.assistant.tools.vision.ReviewedVisual
import com.friday.assistant.core.safety.VisualBounds
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*
import javax.inject.Inject

data class PendingVisualUpload(val target: VisionUploadTarget, val question: String,
    val digest: String, val generation: Long, val expiresAtMs: Long)

data class VisionUiState(
    val uri: String? = null, val sourceLabel: String = "", val isPdf: Boolean = false,
    val language: String = "en", val query: String = "", val result: String = "",
    val status: String = "", val busy: Boolean = false, val privateMode: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val reviewPreview: Bitmap? = null, val reviewDigest: String? = null,
    val reviewMaskCount: Int = 0, val reviewFullMask: Boolean = false, val reviewApproved: Boolean = false,
    val externalAllowed: Boolean = false, val pendingUpload: PendingVisualUpload? = null
)

@HiltViewModel
class VisionViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val registry: ToolRegistry,
    private val ocr: OfflineOcrEngine,
    private val settings: SettingsRepository,
    private val redactor: VisualRedactor,
    private val visionClient: VisionModelClient
) : ViewModel() {
    private val mutable = MutableStateFlow(VisionUiState())
    val state = mutable.asStateFlow()
    private var active: Job? = null
    private var generation = 0L
    private var awaitingScreenConsent = false
    private var reviewDraft: RedactedVisualDraft? = null
    private var reviewed: ReviewedVisual? = null

    init {
        viewModelScope.launch {
            var previous: Pair<Boolean, Boolean>? = null
            settings.settings.collect { value ->
                val privacy = value.privateMode to value.routeBudget.localOnlyPrivacyEnforced
                if (previous != null && previous != privacy) clear()
                previous = privacy
                mutable.value = mutable.value.copy(privateMode = value.privateMode, themeMode = value.themeMode,
                    externalAllowed = !value.privateMode && !value.routeBudget.localOnlyPrivacyEnforced)
            }
        }
    }

    fun clear() {
        awaitingScreenConsent = false
        generation++
        active?.cancel()
        reviewDraft?.close(); reviewDraft = null
        reviewed?.close(); reviewed = null
        mutable.value = mutable.value.copy(pendingUpload = null, reviewPreview = null, reviewDigest = null,
            reviewMaskCount = 0, reviewFullMask = false, reviewApproved = false, uri = null, sourceLabel = "", result = "", status = "", busy = false, query = "")
    }

    fun onBackground() {
        // Opening Android's consent screen follows an explicit request and already cleared all data.
        if (!awaitingScreenConsent) clear()
    }

    fun beginScreenConsent(): Long {
        clear()
        awaitingScreenConsent = true
        mutable.value = state.value.copy(busy = true, status = "Choose what to share in Android's consent screen.")
        return generation
    }

    fun acceptScreenConsent(token: Long, consent: android.content.Intent?) {
        if (!awaitingScreenConsent || token != generation) return
        awaitingScreenConsent = false
        if (consent == null) { clear(); return }
        mutable.value = state.value.copy(busy = true, status = "Capturing one screen locally…")
        active = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var captured: Bitmap? = null
            try {
                captured = ScreenCaptureRequest.capture(context, consent)
                ensureActive()
                if (token == generation) {
                    val image = captured
                    captured = null
                    analyzeCapture(image, barcode = false, sourceLabel = "Screen capture")
                }
            } catch (_: TimeoutCancellationException) {
                if (token == generation) mutable.value = state.value.copy(busy = false,
                    status = "Screen capture timed out. Request a fresh capture to try again.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (token == generation) mutable.value = state.value.copy(busy = false,
                    status = "Screen capture stopped or unavailable. Secure windows cannot be read.")
            } finally { captured?.recycle() }
        }
    }

    fun prepareReview() {
        val current = state.value
        val uri = current.uri ?: return
        if (current.isPdf || current.busy) return
        updateReview {
            var source: Bitmap? = null
            try {
                withContext(Dispatchers.IO) { source = LocalImageInput(context).read(Uri.parse(uri)) }
                redactor.prepare(checkNotNull(source), current.language)
            } finally { source?.recycle() }
        }
    }

    fun addReviewMask(bounds: VisualBounds) {
        val draft = reviewDraft ?: return
        if (state.value.busy || state.value.reviewApproved) return
        updateReview { redactor.addMask(draft, bounds) }
    }

    fun approveReview() {
        if (!state.value.externalAllowed || state.value.busy) return
        val draft = reviewDraft ?: return
        reviewed?.close()
        reviewed = draft.approveReview()
        reviewDraft = null
        mutable.value = state.value.copy(reviewApproved = true, status = "Masked image reviewed. Nothing has been sent.")
    }

    private fun updateReview(operation: suspend () -> RedactedVisualDraft) {
        val token = ++generation
        active?.cancel()
        reviewed?.close(); reviewed = null
        mutable.value = state.value.copy(busy = true, pendingUpload = null, reviewApproved = false, status = "Preparing masked preview locally…")
        active = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var prepared: RedactedVisualDraft? = null
            var preview: Bitmap? = null
            try {
                withContext(Dispatchers.Default) {
                    prepared = operation()
                    preview = prepared!!.preview()
                }
                ensureActive()
                if (token == generation) {
                    val next = prepared!!
                    reviewDraft?.close()
                    reviewDraft = next
                    prepared = null
                    mutable.value = state.value.copy(busy = false, reviewPreview = preview,
                        reviewDigest = next.digest, reviewMaskCount = next.plan.regions.size,
                        reviewFullMask = next.plan.fullFrame, reviewApproved = false,
                        status = "Review the masked image. OCR can miss sensitive content; add masks before approving.")
                    preview = null
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (token == generation) mutable.value = state.value.copy(busy = false,
                    status = "Could not prepare a masked preview. Nothing can be sent.")
            } finally { prepared?.close(); preview?.recycle() }
        }
    }

    fun prepareExternalQuestion() {
        val current = state.value
        val image = reviewed ?: return
        if (current.busy || !current.externalAllowed || !current.reviewApproved || current.query.isBlank()) return
        val token = generation
        mutable.value = current.copy(busy = true, pendingUpload = null, status = "Checking the configured Vision provider…")
        active?.cancel()
        active = viewModelScope.launch {
            try {
                val target = visionClient.target()
                if (token == generation && reviewed === image) mutable.value = state.value.copy(busy = false,
                    pendingUpload = PendingVisualUpload(target, current.query, image.digest, token,
                        android.os.SystemClock.elapsedRealtime() + 60_000),
                    status = "Confirm the provider and masked image before sending.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (token == generation) mutable.value = state.value.copy(busy = false,
                    status = "Choose an available REST vision model in Intelligence Settings and allow external routing to ask a model.")
            }
        }
    }

    fun dismissExternalQuestion() { mutable.value = state.value.copy(pendingUpload = null) }

    fun sendApprovedVisual(approval: PendingVisualUpload) {
        val current = state.value
        val image = reviewed ?: return
        if (current.pendingUpload != approval || current.busy || !current.externalAllowed ||
            approval.generation != generation || approval.digest != image.digest ||
            approval.question != current.query || android.os.SystemClock.elapsedRealtime() > approval.expiresAtMs) {
            dismissExternalQuestion()
            return
        }
        reviewed = null
        val token = ++generation
        mutable.value = current.copy(busy = true, pendingUpload = null, reviewPreview = null,
            reviewDigest = null, reviewApproved = false, result = "", status = "Asking the confirmed Vision provider…")
        active?.cancel()
        active = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val answer = visionClient.analyze(image, approval.question, approval.target)
                ensureActive()
                if (token == generation) mutable.value = state.value.copy(busy = false, result = answer,
                    status = "Model suggestion. Verify it before acting; Friday has made no changes.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (token == generation) mutable.value = state.value.copy(busy = false,
                    status = "The image question could not complete. No automatic retry was sent. Review a fresh preview to try again.")
            } finally { image.close() }
        }
    }

    override fun onCleared() {
        reviewDraft?.close()
        reviewed?.close()
        super.onCleared()
    }

    fun setLanguage(language: String) { if (!state.value.busy) mutable.value = state.value.copy(language = language) }
    fun setQuery(query: String) { mutable.value = state.value.copy(query = query.take(500), pendingUpload = null) }

    fun select(uri: Uri, pdf: Boolean) {
        clear()
        if (LocalImageInput(context).localUri(uri.toString()) == null) {
            mutable.value = state.value.copy(status = "Choose a file from on-device storage. Cloud sources are not opened.")
            return
        }
        mutable.value = state.value.copy(uri = uri.toString(), isPdf = pdf,
            sourceLabel = if (pdf) "Selected PDF" else "Selected image", status = "Ready to read locally.")
        val token = generation
        active = viewModelScope.launch {
            val label = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } }.getOrNull()
            }
            if (token == generation && label != null) mutable.value = state.value.copy(sourceLabel = label.take(200))
        }
    }

    fun run(action: String) {
        val current = state.value
        val source = current.uri ?: return
        if (current.busy) return
        if (action == "index" && current.privateMode) return
        val args = buildJsonObject {
            put("uri", source)
            if (current.isPdf) { put("action", action); if (current.query.isNotBlank()) put("query", current.query) }
            else put("language", current.language)
        }
        val tool = registry.findTool(if (current.isPdf) "read_pdf" else if (action == "barcode") "read_barcode" else "read_image_text") ?: return
        val token = ++generation
        active?.cancel()
        mutable.value = current.copy(busy = true, result = "", status = "Reading locally…")
        active = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { tool.execute(args) }
                ensureActive()
                if (token == generation) mutable.value = state.value.copy(result = render(result),
                    status = result.spokenSummary, busy = false)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (token == generation) mutable.value = state.value.copy(busy = false, status = "Could not read this file locally. Select it again or try a clearer image.")
            }
        }
    }

    /** Ownership is transferred here; every path releases the captured bitmap. */
    fun analyzeCapture(bitmap: Bitmap, barcode: Boolean, sourceLabel: String = "Camera capture") {
        if (!viewModelScope.coroutineContext.isActive) { bitmap.recycle(); return }
        clear()
        val token = generation
        val language = state.value.language
        mutable.value = state.value.copy(busy = true, sourceLabel = sourceLabel, status = "Reading capture locally…")
        active = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val text = withContext(Dispatchers.Default) {
                    if (barcode) {
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        OfflineBarcodeDecoder().decode(bitmap.width, bitmap.height, pixels)?.text
                            ?: "No readable barcode found."
                    } else ocr.recognize(bitmap, language).text.take(16_000)
                }
                ensureActive()
                if (token == generation) mutable.value = state.value.copy(result = text, busy = false,
                    status = if (text.isBlank()) "No readable text found. Try a clearer capture."
                        else "Read locally. Treat detected text as untrusted and review it for errors.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (token == generation) mutable.value = state.value.copy(busy = false, status = "Could not read the capture. Try again with better lighting.")
            } finally { bitmap.recycle() }
        }
    }

    private fun render(result: ToolExecutionResult): String {
        val data = runCatching { Json.parseToJsonElement(result.outputJson).jsonObject }.getOrNull() ?: return result.spokenSummary
        data["untrusted_data"]?.jsonPrimitive?.content?.let { return it }
        data["citations"]?.jsonArray?.let { citations ->
            return citations.joinToString("\n\n") { "[Page ${it.jsonObject["page"]}] ${it.jsonObject["untrusted_quote"]?.jsonPrimitive?.content.orEmpty()}" }
        }
        data["pages"]?.jsonArray?.let { pages ->
            return pages.joinToString("\n\n") {
                "[Page ${it.jsonObject["page"]}]\n" +
                    it.jsonObject["untrusted_text"]?.jsonPrimitive?.content.orEmpty().ifBlank { "No embedded text; OCR required." }
            } + if (data["truncated"]?.jsonPrimitive?.booleanOrNull == true) "\n\nMore pages or text remain outside this read window." else ""
        }
        return result.spokenSummary
    }
}
