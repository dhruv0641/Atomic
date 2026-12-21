package com.friday.assistant.ui.vision

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.friday.assistant.core.logging.SafeLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Transparent fallback Activity that requests a single-use MediaProjection consent token
 * (Android 14+ requires a fresh token per capture) and returns an in-memory Bitmap without
 * saving anything to disk.
 */
class ScreenCaptureConsentActivity : ComponentActivity() {

    private val consentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode != RESULT_OK || data == null) {
            SafeLog.w(TAG, "MediaProjection consent denied or cancelled (resultCode=${result.resultCode})")
            pendingResult?.complete(
                Result.failure(IllegalStateException("Screen capture permission was cancelled."))
            )
            finish()
            return@registerForActivityResult
        }
        SafeLog.i(TAG, "MediaProjection single-use consent granted; capturing one frame")
        lifecycleScope.launch {
            val outcome = runCatching { ScreenCaptureRequest.capture(applicationContext, data) }
            if (outcome.isSuccess) {
                val bmp = outcome.getOrThrow()
                SafeLog.i(TAG, "MediaProjection single-frame capture succeeded (${bmp.width}x${bmp.height})")
                val def = pendingResult
                if (def != null && def.isActive) {
                    def.complete(Result.success(bmp))
                } else {
                    bmp.recycle()
                }
            } else {
                SafeLog.w(TAG, "MediaProjection capture failed: ${outcome.exceptionOrNull()?.message}")
                pendingResult?.complete(outcome)
            }
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mgr = getSystemService(MediaProjectionManager::class.java)
        if (mgr == null) {
            pendingResult?.complete(
                Result.failure(IllegalStateException("Screen capture service is unavailable on this device."))
            )
            finish()
            return
        }
        runCatching {
            consentLauncher.launch(mgr.createScreenCaptureIntent())
        }.onFailure { err ->
            SafeLog.w(TAG, "Failed to launch MediaProjection consent: ${err.message}")
            pendingResult?.complete(Result.failure(err))
            finish()
        }
    }

    override fun onDestroy() {
        val def = pendingResult
        if (isFinishing && def != null && !def.isCompleted) {
            def.complete(Result.failure(IllegalStateException("Screen capture consent closed before completion.")))
        }
        if (isFinishing) pendingResult = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ScreenCaptureConsent"

        @Volatile
        private var pendingResult: CompletableDeferred<Result<Bitmap>>? = null

        suspend fun requestSingleFrame(context: Context, timeoutMs: Long = 20_000L): Result<Bitmap> {
            val deferred = CompletableDeferred<Result<Bitmap>>()
            pendingResult?.cancel()
            pendingResult = deferred
            val intent = Intent(context, ScreenCaptureConsentActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            return try {
                context.startActivity(intent)
                withTimeoutOrNull(timeoutMs) { deferred.await() }
                    ?: Result.failure(IllegalStateException("Screen capture consent timed out."))
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                if (pendingResult === deferred) pendingResult = null
            }
        }
    }
}
