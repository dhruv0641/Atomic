package com.friday.assistant.tools.vision

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.googlecode.tesseract.android.TessBaseAPI
import com.friday.assistant.core.safety.VisualBounds
import com.friday.assistant.core.safety.VisualTextLine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class OcrText(val text: String, val confidence: Int, val elapsedMs: Long,
    val lines: List<VisualTextLine> = emptyList(), val layoutComplete: Boolean = false)

/** Bundled Tesseract models. No runtime downloads, cloud SDK, images or transcripts on disk. */
@Singleton
class OfflineOcrEngine @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val mutex = Mutex()

    suspend fun recognize(bitmap: Bitmap, language: String, includeLayout: Boolean = false): OcrText = mutex.withLock {
        withContext(Dispatchers.IO) {
            val model = MODEL_LANGUAGES[language] ?: error("Unsupported OCR language")
            require(bitmap.width <= 2048 && bitmap.height <= 2048)
            val coroutine = currentCoroutineContext()
            coroutine.ensureActive()
            val root = File(context.noBackupFilesDir, "ocr/tessdata-fast-4.1.0")
            val data = File(root, "tessdata").apply { check(mkdirs() || isDirectory) }
            val destination = File(data, "$model.traineddata")
            if (!destination.exists()) {
                val temporary = File(data, "$model.tmp")
                try {
                    context.assets.open("tessdata/$model.traineddata").use { input ->
                        temporary.outputStream().use { output -> input.copyTo(output) }
                    }
                    check(temporary.renameTo(destination)) { "Model installation failed" }
                } finally { temporary.delete() }
            }
            val started = SystemClock.elapsedRealtime()
            var timedOut = false
            lateinit var api: TessBaseAPI
            api = TessBaseAPI {
                if (!coroutine.isActive || SystemClock.elapsedRealtime() - started > 15_000L) {
                    timedOut = true
                    api.stop()
                }
            }
            try {
                check(api.init(root.absolutePath + "/", model, TessBaseAPI.OEM_LSTM_ONLY)) { "OCR model unavailable" }
                api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
                api.setVariable("user_defined_dpi", "300")
                api.setImage(bitmap)
                // This recognition entry point supports cancellation/progress callbacks.
                api.getHOCRText(0)
                coroutine.ensureActive()
                check(!timedOut) { "OCR recognition deadline exceeded" }
                val text = api.getUTF8Text().trim()
                val lines = mutableListOf<VisualTextLine>()
                var complete = includeLayout
                if (includeLayout && text.isNotBlank()) {
                    val iterator = api.resultIterator
                    try {
                        iterator.begin()
                        val level = TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE
                        do {
                            coroutine.ensureActive()
                            if (lines.size >= 1024 || SystemClock.elapsedRealtime() - started > 15_000L) {
                                complete = false
                                break
                            }
                            val line = iterator.getUTF8Text(level)?.trim().orEmpty()
                            if (line.isNotEmpty()) {
                                val rect = iterator.getBoundingRect(level)
                                lines += VisualTextLine(line, VisualBounds(rect.left, rect.top, rect.right, rect.bottom),
                                    iterator.confidence(level))
                            }
                        } while (iterator.next(level))
                    } finally { iterator.delete() }
                }
                OcrText(text, api.meanConfidence(), SystemClock.elapsedRealtime() - started, lines, complete)
            } finally {
                api.recycle()
            }
        }
    }

    companion object {
        val MODEL_LANGUAGES = mapOf("en" to "eng", "hi" to "hin", "gu" to "guj")
    }
}
