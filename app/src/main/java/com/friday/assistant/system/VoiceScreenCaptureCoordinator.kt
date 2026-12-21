package com.friday.assistant.system

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.ScreenControlPolicy
import com.friday.assistant.core.safety.UntrustedSource
import com.friday.assistant.core.safety.UntrustedText
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.core.ScreenVisionCaptureHandler
import com.friday.assistant.tools.vision.OfflineOcrEngine
import com.friday.assistant.ui.vision.ScreenCaptureConsentActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Coordinates voice-triggered in-memory screenshot capture:
 * 1. Checks Screen Control Allowlist & hard-blocked safety policy (clear Settings guidance).
 * 2. Tries AccessibilityService.takeScreenshot() first (API 30+, zero consent popup).
 * 3. Falls back to transparent ScreenCaptureConsentActivity (single-use MediaProjection token)
 *    except when Android reports ERROR_TAKE_SCREENSHOT_SECURE_WINDOW.
 * 4. Extracts visible text locally via OfflineOcrEngine (downscaling to <= 2048px);
 *    never saves images to disk and always recycles bitmaps in finally.
 */
@Singleton
class VoiceScreenCaptureCoordinator @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val offlineOcrEngine: OfflineOcrEngine
) : ScreenVisionCaptureHandler {

    override suspend fun captureAndAnalyze(question: String?): ToolExecutionResult {
        SafeLog.i(TAG, "Voice visual screen request received (questionLen=${question?.length ?: 0})")
        val a11yService = FridayAccessibilityService.activeInstance
        val fgPkg = a11yService?.currentForegroundPackage()

        if (!fgPkg.isNullOrBlank()) {
            if (ScreenControlPolicy.isHardBlocked(fgPkg)) {
                SafeLog.w(TAG, "Blocked visual capture on hard-blocked package '$fgPkg'")
                return failureResult(
                    route = "POLICY_BLOCKED",
                    error = "HARD_BLOCKED_APP",
                    message = "This app ($fgPkg) is protected by Friday safety policy and cannot be captured."
                )
            }
            val allowlist = settingsRepository.settings.first().screenControlAllowlist
            if (!ScreenControlPolicy.isAutomationPermitted(fgPkg, allowlist)) {
                SafeLog.w(TAG, "Package '$fgPkg' not in Screen Control Allowlist")
                return failureResult(
                    route = "ALLOWLIST_BLOCKED",
                    error = "NOT_ALLOWLISTED",
                    message = "App '$fgPkg' is not on your Screen Control Allowlist. Open Friday -> Settings -> Screen Control Allowlist to allow it."
                )
            }
        }

        var capturedBitmap: Bitmap? = null
        var ocrBitmap: Bitmap? = null
        var routeChosen = "NONE"
        var fallbackReason: String? = null

        try {
            if (a11yService != null) {
                routeChosen = "ACCESSIBILITY_TAKE_SCREENSHOT"
                SafeLog.i(TAG, "Route chosen: ACCESSIBILITY_TAKE_SCREENSHOT (pkg=${fgPkg ?: "unknown"})")
                when (val shot = a11yService.takeScreenshotBitmap()) {
                    is FridayAccessibilityService.AccessibilityCaptureResult.Success -> {
                        capturedBitmap = shot.bitmap
                        SafeLog.i(TAG, "Capture succeeded via Accessibility (${shot.width}x${shot.height}, ${shot.elapsedMs}ms)")
                    }
                    is FridayAccessibilityService.AccessibilityCaptureResult.Failure -> {
                        fallbackReason = "a11y_err_${shot.errorCode}"
                        if (shot.errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) {
                            SafeLog.w(TAG, "Aborting fallback because screen is SECURE_WINDOW")
                            return failureResult(routeChosen, fallbackReason, shot.userMessage)
                        }
                        if (shot.errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                            return failureResult(routeChosen, fallbackReason, shot.userMessage)
                        }
                        SafeLog.w(TAG, "Accessibility capture failed (${shot.errorCode}); falling back to MediaProjection consent")
                    }
                }
            } else {
                fallbackReason = "a11y_service_unbound"
                SafeLog.w(TAG, "FridayAccessibilityService not bound; falling back to MediaProjection consent")
            }

            if (capturedBitmap == null) {
                routeChosen = "MEDIA_PROJECTION_FALLBACK"
                SafeLog.i(TAG, "Route chosen: MEDIA_PROJECTION_FALLBACK (reason=${fallbackReason ?: "unavailable"})")
                val mpOutcome = ScreenCaptureConsentActivity.requestSingleFrame(context)
                capturedBitmap = mpOutcome.getOrElse { err ->
                    SafeLog.w(TAG, "MediaProjection fallback failed: ${err.message}")
                    return failureResult(
                        route = routeChosen,
                        error = fallbackReason ?: "MEDIA_PROJECTION_FAILED",
                        message = err.message ?: "Screen capture failed. Enable Friday Screen Control in Accessibility Settings."
                    )
                }
            }

            val bmp = capturedBitmap
            val w = bmp.width
            val h = bmp.height
            val prepared = scaleForOcrIfNeeded(bmp, MAX_OCR_DIM_PX)
            if (prepared !== bmp) ocrBitmap = prepared

            val settings = settingsRepository.settings.first()
            val ocrLang = when (settings.language.bcp47.substringBefore('-').lowercase()) {
                "hi" -> "hi"
                "gu" -> "gu"
                else -> "en"
            }
            val ocrText = runCatching {
                offlineOcrEngine.recognize(prepared, language = ocrLang).text.trim()
            }.onFailure { err ->
                SafeLog.w(TAG, "Offline OCR on screenshot failed: ${err.message}")
            }.getOrDefault("")

            val untrusted = if (ocrText.isNotBlank()) {
                UntrustedText.wrap(UntrustedSource.SCREEN_UI_TREE, ocrText.take(2_500))
            } else null

            val summary = buildString {
                append("Captured screen (${w}x${h}) via ")
                append(if (routeChosen == "ACCESSIBILITY_TAKE_SCREENSHOT") "Accessibility" else "MediaProjection")
                append(". ")
                if (ocrText.isNotBlank()) {
                    append("Visible text: ")
                    append(ocrText.replace('\n', ' ').take(220))
                } else {
                    append("No readable text was detected locally. Open Friday -> Vision to review and ask a vision model.")
                }
            }
            SafeLog.i(TAG, "Visual capture complete (route=$routeChosen, size=${w}x${h}, ocrLen=${ocrText.length})")
            return ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("route", routeChosen)
                    put("width", w)
                    put("height", h)
                    fgPkg?.let { put("packageName", it) }
                    fallbackReason?.let { put("fallbackReason", it) }
                    question?.let { put("question", it) }
                    put("savedToDisk", false)
                    put("ocrTextLength", ocrText.length)
                    untrusted?.let { put("untrustedScreenText", it.asQuotedModelContext()) }
                }.toString(),
                spokenSummary = summary
            )
        } finally {
            runCatching { ocrBitmap?.recycle() }
            runCatching { capturedBitmap?.recycle() }
        }
    }

    private fun scaleForOcrIfNeeded(source: Bitmap, maxDim: Int): Bitmap {
        val largest = max(source.width, source.height)
        if (largest <= maxDim) return source
        val scale = maxDim.toFloat() / largest.toFloat()
        val targetW = (source.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (source.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, targetW, targetH, true)
    }

    private fun failureResult(route: String, error: String, message: String): ToolExecutionResult =
        ToolExecutionResult(
            success = false,
            outputJson = buildJsonObject {
                put("success", false)
                put("route", route)
                put("error", error)
                put("savedToDisk", false)
            }.toString(),
            spokenSummary = message
        )

    companion object {
        private const val TAG = "VoiceScreenCapture"
        private const val MAX_OCR_DIM_PX = 2048
    }
}
