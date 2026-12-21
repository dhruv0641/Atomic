package com.friday.assistant.ui.vision

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.UUID

/** One explicit OS consent result, one frame, no retained projection token or file. */
object ScreenCaptureRequest {
    private val mutex = Mutex()
    private val lock = Any()
    private data class Pending(val id: String, val continuation: CancellableContinuation<Bitmap>)
    private var pending: Pending? = null

    suspend fun capture(context: Context, consent: Intent): Bitmap = mutex.withLock {
        withTimeout(12_000) {
            suspendCancellableCoroutine { continuation ->
                val id = UUID.randomUUID().toString()
                synchronized(lock) { check(pending == null); pending = Pending(id, continuation) }
                continuation.invokeOnCancellation {
                    synchronized(lock) { if (pending?.id == id) pending = null }
                    context.stopService(Intent(context, ScreenCaptureService::class.java))
                }
                try {
                    ContextCompat.startForegroundService(context, Intent(context, ScreenCaptureService::class.java)
                        .putExtra("request_id", id).putExtra("consent", consent))
                } catch (_: Exception) {
                    fail(id)
                }
            }
        }
    }

    fun isPending(id: String): Boolean = synchronized(lock) {
        pending?.let { it.id == id && it.continuation.isActive } == true
    }

    fun complete(id: String, bitmap: Bitmap) {
        val target = take(id)
        if (target == null) bitmap.recycle()
        else target.resume(bitmap, onCancellation = { _, value, _ -> value.recycle() })
    }

    fun fail(id: String) {
        take(id)?.resumeWith(Result.failure(IllegalStateException("Screen capture stopped or unavailable.")))
    }

    private fun take(id: String): CancellableContinuation<Bitmap>? = synchronized(lock) {
        if (pending?.id != id) null else pending!!.continuation.also { pending = null }
    }
}
