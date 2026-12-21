package com.friday.assistant

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.tools.vision.LocalImageInput
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ImageOrientationInstrumentedTest {
    @Test fun localImportsApplyAllEightExifOrientationsAfterBoundedDecode() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "orientation_${java.util.UUID.randomUUID()}.jpg")
        val source = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888)
        val colors = intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW, Color.CYAN, Color.MAGENTA)
        val canvas = Canvas(source)
        colors.forEachIndexed { index, color ->
            val x = (index % 2) * 100f
            val y = (index / 2) * 100f
            canvas.drawRect(x, y, x + 100, y + 100, Paint().apply { this.color = color })
        }
        val expected = listOf(
            intArrayOf(0, 1, 2, 3, 4, 5), intArrayOf(1, 0, 3, 2, 5, 4),
            intArrayOf(5, 4, 3, 2, 1, 0), intArrayOf(4, 5, 2, 3, 0, 1),
            intArrayOf(0, 2, 4, 1, 3, 5), intArrayOf(4, 2, 0, 5, 3, 1),
            intArrayOf(5, 3, 1, 4, 2, 0), intArrayOf(1, 3, 5, 0, 2, 4))
        try {
            expected.forEachIndexed { index, order ->
                file.outputStream().use { source.compress(Bitmap.CompressFormat.JPEG, 100, it) }
                ExifInterface(file.absolutePath).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION, (index + 1).toString())
                    saveAttributes()
                }
                val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
                val image = LocalImageInput(context).read(uri)
                try {
                    val columns = if (index < 4) 2 else 3
                    assertEquals(columns * 100, image.width)
                    order.forEachIndexed { cell, colorIndex ->
                        val actual = image.getPixel((cell % columns) * 100 + 50, (cell / columns) * 100 + 50)
                        val wanted = colors[colorIndex]
                        assertTrue("Orientation ${index + 1}, cell $cell differs",
                            kotlin.math.abs(Color.red(actual) - Color.red(wanted)) < 10 &&
                            kotlin.math.abs(Color.green(actual) - Color.green(wanted)) < 10 &&
                            kotlin.math.abs(Color.blue(actual) - Color.blue(wanted)) < 10)
                    }
                } finally { image.recycle() }
                val small = LocalImageInput(context).read(uri, maxEdge = 100)
                try { assertTrue(small.width <= 100 && small.height <= 100) } finally { small.recycle() }
            }
        } finally { source.recycle(); file.delete() }
    }
}
