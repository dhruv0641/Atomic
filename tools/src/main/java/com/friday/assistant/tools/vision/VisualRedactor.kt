package com.friday.assistant.tools.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.friday.assistant.core.safety.VisualBounds
import com.friday.assistant.core.safety.VisualRedactionPolicy
import com.friday.assistant.core.safety.VisualRedactionPlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/** Contains only a flattened masked PNG. The original pixels/metadata are never encoded. */
class RedactedVisualDraft internal constructor(
    private val png: ByteArray,
    val plan: VisualRedactionPlan,
    val width: Int,
    val height: Int
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    val digest: String = MessageDigest.getInstance("SHA-256").digest(png).joinToString("") { "%02x".format(it) }

    @Synchronized fun preview(): Bitmap {
        check(!closed.get())
        return checkNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
    }

    /** Called only by an explicit review button; the approval binds these exact masked bytes. */
    @Synchronized fun approveReview(): ReviewedVisual {
        check(!closed.get())
        val payload = ReviewedVisual(png.copyOf(), digest)
        close()
        return payload
    }

    @Synchronized override fun close() { if (closed.compareAndSet(false, true)) png.fill(0) }
}

/** External adapters accept this type, never a Bitmap, URI or unreviewed draft. */
class ReviewedVisual internal constructor(private val png: ByteArray, val digest: String) : AutoCloseable {
    private var closed = false
    @Synchronized fun encodedPngCopy(): ByteArray { check(!closed); return png.copyOf() }
    @Synchronized override fun close() { if (!closed) { closed = true; png.fill(0) } }
}

@Singleton
class VisualRedactor @Inject constructor(private val ocr: OfflineOcrEngine) {
    /** Input ownership stays with the caller. Uncertain OCR results produce a full-frame mask. */
    suspend fun prepare(source: Bitmap, language: String, manual: List<VisualBounds> = emptyList()): RedactedVisualDraft =
        withContext(Dispatchers.Default) {
            require(source.width in 1..2048 && source.height in 1..2048)
            val result = ocr.recognize(source, language, includeLayout = true)
            ensureActive()
            val plan = VisualRedactionPolicy.plan(source.width, source.height, result.text,
                result.lines, result.layoutComplete, manual)
            flatten(source, plan)
        }

    /** Additional masks only paint over an already flattened draft; they cannot reveal pixels. */
    fun addMask(draft: RedactedVisualDraft, bounds: VisualBounds): RedactedVisualDraft {
        require(draft.plan.regions.size < 1088)
        val preview = draft.preview()
        try {
            val full = bounds == VisualBounds(0, 0, draft.width, draft.height)
            return flatten(preview, draft.plan.copy(
                regions = if (full) listOf(bounds) else draft.plan.regions + bounds,
                reasons = draft.plan.reasons + com.friday.assistant.core.safety.VisualMaskReason.MANUAL,
                fullFrame = draft.plan.fullFrame || full))
        } finally { preview.recycle() }
    }

    internal fun flatten(source: Bitmap, plan: VisualRedactionPlan): RedactedVisualDraft {
        val masked = source.copy(Bitmap.Config.ARGB_8888, true) ?: error("Image unavailable")
        try {
            val canvas = Canvas(masked)
            val paint = Paint().apply { color = Color.BLACK; isAntiAlias = false; style = Paint.Style.FILL }
            plan.regions.forEach { rect ->
                require(rect.left >= 0 && rect.top >= 0 && rect.right <= masked.width && rect.bottom <= masked.height &&
                    rect.right > rect.left && rect.bottom > rect.top)
                canvas.drawRect(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat(), paint)
            }
            val stream = ByteArrayOutputStream()
            check(masked.compress(Bitmap.CompressFormat.PNG, 100, stream))
            val bytes = stream.toByteArray()
            require(bytes.size <= 8 * 1024 * 1024) { "Masked image exceeds upload budget" }
            return RedactedVisualDraft(bytes, plan, masked.width, masked.height)
        } finally { masked.recycle() }
    }
}
