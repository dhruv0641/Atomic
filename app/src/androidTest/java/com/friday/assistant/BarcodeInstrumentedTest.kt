package com.friday.assistant

import android.graphics.Bitmap
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.tools.vision.ReadBarcodeTool
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class BarcodeInstrumentedTest {
    @Test fun localImageDecodeAndUnsafeSourceRejection(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = dagger.hilt.android.EntryPointAccessors.fromApplication(context.applicationContext,
            com.friday.assistant.system.FridaySystemEntryPoint::class.java)
        val tool = deps.toolRegistry().findTool("read_barcode") as ReadBarcodeTool
        val settings = deps.settingsRepository()
        val original = settings.settings.first()
        val text = "https://example.invalid/barcode-test"
        val matrix = MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, 400, 400)
        val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        val file = File(context.cacheDir, "barcode_${java.util.UUID.randomUUID()}.png")
        try {
            bitmap.setPixels(IntArray(400 * 400) { i ->
                if (matrix[i % 400, i / 400]) 0xff000000.toInt() else -1
            }, 0, 400, 0, 0, 400, 400)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
            val args = buildJsonObject { put("uri", uri.toString()) }
            assertTrue(tool.prepare(args).readyToConfirmOrExecute)
            settings.update { it.copy(privateMode = true) }
            val result = tool.execute(args)
            assertTrue(result.outputJson, result.success)
            assertTrue(result.outputJson.contains(text))
            assertTrue(tool.verify(result).verified)
            assertFalse("Decoded links must not be spoken automatically", result.spokenSummary.contains(text))
            for (source in listOf("https://example.invalid/image.png", "file:///data/local/tmp/image.png",
                "content://media/picker/0/com.example.cloud/media/1",
                "content://com.google.android.apps.docs.storage/image/123")) {
                val unsafe = buildJsonObject { put("uri", source) }
                assertFalse(tool.prepare(unsafe).readyToConfirmOrExecute)
                assertFalse(tool.execute(unsafe).success)
            }
            file.writeText("not an image")
            assertFalse(tool.execute(args).success)
        } finally {
            settings.update { original }
            bitmap.recycle()
            file.delete()
        }
    }
}
