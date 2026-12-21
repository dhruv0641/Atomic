package com.friday.assistant

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.system.FridaySystemEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class OcrInstrumentedTest {
    @Test fun printedEnglishHindiGujaratiAreEvaluatedOfflineInPrivateMode(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context.applicationContext, FridaySystemEntryPoint::class.java)
        val settings = deps.settingsRepository()
        val original = settings.settings.first()
        val tool = deps.toolRegistry().findTool("read_image_text")!!
        val directory = File(context.cacheDir, "ocr_test_${java.util.UUID.randomUUID()}").apply { mkdirs() }
        try {
            settings.update { it.copy(privateMode = true) }
            for ((language, expected) in listOf(
                "en" to "Friday reads local text",
                "hi" to "भारत की राजधानी दिल्ली है",
                "gu" to "ગુજરાતની રાજધાની ગાંધીનગર છે"
            )) {
                val image = Bitmap.createBitmap(2000, 400, Bitmap.Config.ARGB_8888)
                val file = File(directory, "$language.png")
                try {
                    val canvas = Canvas(image)
                    canvas.drawColor(Color.WHITE)
                    canvas.drawText(expected, 60f, 210f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.BLACK
                        textSize = 88f
                    })
                    file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally { image.recycle() }
                val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
                val args = buildJsonObject { put("uri", uri.toString()); put("language", language) }
                assertTrue(tool.prepare(args).readyToConfirmOrExecute)
                val result = tool.execute(args)
                assertTrue("OCR failed for $language: ${result.spokenSummary}", result.success)
                assertTrue(tool.verify(result).verified)
                val data = Json.parseToJsonElement(result.outputJson).jsonObject
                val recognized = data.getValue("untrusted_data").jsonPrimitive.content
                val errorRate = distance(expected.filterNot(Char::isWhitespace), recognized.filterNot(Char::isWhitespace)).toDouble() /
                    expected.filterNot(Char::isWhitespace).length
                android.util.Log.i("OcrEval", "language=$language cer=$errorRate confidence=${data["confidence"]} elapsed_ms=${data["elapsed_ms"]}")
                assertTrue("Printed fixture OCR error rate too high for $language: $errorRate", errorRate <= 0.4)
                assertTrue(data.getValue("offline").jsonPrimitive.boolean)
                assertFalse(result.spokenSummary.contains(recognized))
            }
            val invalid = buildJsonObject { put("uri", "https://example.invalid/photo.jpg"); put("language", "en") }
            assertFalse(tool.prepare(invalid).readyToConfirmOrExecute)
            assertFalse(tool.execute(invalid).success)
        } finally {
            settings.update { original }
            directory.deleteRecursively()
        }
    }

    private fun distance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val row = IntArray(b.length + 1)
            row[0] = i + 1
            for (j in b.indices) row[j + 1] = minOf(row[j] + 1, previous[j + 1] + 1,
                previous[j] + if (a[i] == b[j]) 0 else 1)
            previous = row
        }
        return previous[b.length]
    }
}
