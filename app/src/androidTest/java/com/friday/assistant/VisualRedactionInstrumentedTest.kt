package com.friday.assistant

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.safety.VisualBounds
import com.friday.assistant.tools.vision.OfflineOcrEngine
import com.friday.assistant.tools.vision.VisualRedactor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualRedactionInstrumentedTest {
    @Test fun sensitiveOcrAndManualRegionsBecomeOpaquePixelsInReviewedPng(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ocr = OfflineOcrEngine(context)
        val image = Bitmap.createBitmap(1800, 700, Bitmap.Config.ARGB_8888)
        Canvas(image).apply {
            drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 65f }
            drawText("Welcome to Friday", 50f, 130f, paint)
            drawText("Email: person@example.com", 50f, 280f, paint)
            drawText("Phone: +91 98765 43210", 50f, 430f, paint)
        }
        val manual = VisualBounds(1400, 500, 1700, 650)
        val draft = VisualRedactor(ocr).prepare(image, "en", listOf(manual))
        try {
            assertFalse("Clean upright fixture should provide complete line geometry", draft.plan.fullFrame)
            assertTrue(draft.plan.regions.size >= 3)
            val preview = draft.preview()
            try {
                draft.plan.regions.forEach { rect ->
                    assertEquals(Color.BLACK, preview.getPixel(rect.left, rect.top))
                    assertEquals(Color.BLACK, preview.getPixel(rect.right - 1, rect.bottom - 1))
                }
                assertEquals("Unmasked background should remain", Color.WHITE, preview.getPixel(1790, 10))
            } finally { preview.recycle() }
            val approved = draft.approveReview()
            try {
                try { draft.preview(); fail("Reviewed draft should be closed") } catch (_: IllegalStateException) { }
                val bytes = approved.encodedPngCopy()
                try {
                    assertEquals("PNG", String(bytes, 1, 3, Charsets.US_ASCII))
                    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    try {
                        assertEquals(Color.BLACK, decoded.getPixel(1500, 550))
                        val text = ocr.recognize(decoded, "en").text
                        assertFalse(text.contains("example.com", true))
                        assertFalse(text.contains("98765"))
                        assertTrue(text.contains("Friday", true))
                    } finally { decoded.recycle() }
                } finally { bytes.fill(0) }
            } finally { approved.close() }
            try { approved.encodedPngCopy(); fail("Closed payload should be inaccessible") } catch (_: IllegalStateException) { }
        } finally { draft.close(); image.recycle() }
    }
}
