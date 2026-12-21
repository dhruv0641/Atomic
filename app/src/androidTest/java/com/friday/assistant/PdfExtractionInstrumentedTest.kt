package com.friday.assistant

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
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
class PdfExtractionInstrumentedTest {
    @Test fun pageTextAndBlankPageAreExtractedByIsolatedWorkerInPrivateMode(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context.applicationContext, FridaySystemEntryPoint::class.java)
        val settings = deps.settingsRepository()
        val original = settings.settings.first()
        val tool = deps.toolRegistry().findTool("read_pdf")!!
        val file = File(context.cacheDir, "pdf_${java.util.UUID.randomUUID()}.pdf")
        val memory = EntryPointAccessors.fromApplication(context.applicationContext, PrivacyBoundaryDependencies::class.java).memoryStore()
        var indexedSource: String? = null
        try {
            val pdf = PdfDocument()
            try {
                val first = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
                first.canvas.drawText("Friday local document evidence.", 50f, 100f, Paint().apply { textSize = 22f })
                pdf.finishPage(first)
                val second = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, 2).create())
                pdf.finishPage(second)
                file.outputStream().use { pdf.writeTo(it) }
            } finally { pdf.close() }
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
            settings.update { it.copy(privateMode = true) }
            val args = buildJsonObject { put("uri", uri.toString()); put("page_limit", 2) }
            val result = tool.execute(args)
            assertTrue(result.outputJson, result.success)
            assertTrue(tool.verify(result).verified)
            val data = Json.parseToJsonElement(result.outputJson).jsonObject
            assertTrue(data.getValue("isolated").jsonPrimitive.boolean)
            assertFalse(data.getValue("network_permission").jsonPrimitive.boolean)
            val pages = data.getValue("pages").jsonArray
            assertEquals(2, pages.size)
            assertTrue(pages[0].jsonObject.getValue("untrusted_text").jsonPrimitive.content.contains("Friday"))
            assertEquals(1, pages[0].jsonObject.getValue("page").jsonPrimitive.int)
            assertTrue(pages[1].jsonObject.getValue("ocr_required").jsonPrimitive.boolean)
            val limited = tool.execute(buildJsonObject { put("uri", uri.toString()); put("page_limit", 1) })
            assertTrue(limited.success)
            assertTrue(Json.parseToJsonElement(limited.outputJson).jsonObject.getValue("truncated").jsonPrimitive.boolean)
            val summary = tool.execute(buildJsonObject { put("uri", uri.toString()); put("action", "summarize") })
            assertTrue(summary.success)
            val answer = tool.execute(buildJsonObject { put("uri", uri.toString()); put("action", "ask"); put("query", "evidence") })
            assertTrue(answer.success)
            assertTrue(answer.outputJson.contains("untrusted_quote"))
            assertFalse(tool.execute(buildJsonObject { put("uri", uri.toString()); put("action", "ask"); put("query", "unicorn") }).success)
            val indexArgs = buildJsonObject { put("uri", uri.toString()); put("action", "index") }
            assertTrue(tool.prepare(indexArgs).forceConfirmation)
            assertFalse(tool.execute(indexArgs).success)
            settings.update { it.copy(privateMode = false, memoryEnabled = true) }
            indexedSource = uri.toString()
            val indexed = tool.execute(indexArgs)
            assertTrue(indexed.outputJson, indexed.success)
            assertTrue(memory.getRelevantMemories("Friday local document evidence").none { it.sourceReference == uri.toString() })
            val stored = tool.execute(buildJsonObject {
                put("action", "search_index"); put("uri", uri.toString()); put("query", "evidence")
            })
            assertTrue(stored.outputJson, stored.success)
            assertTrue(tool.verify(stored).verified)
            settings.update { it.copy(privateMode = true) }
            assertFalse(tool.execute(buildJsonObject {
                put("action", "search_index"); put("uri", uri.toString()); put("query", "evidence")
            }).success)
            file.writeText("malformed PDF fixture")
            assertFalse(tool.execute(args).success)
            assertFalse(tool.execute(buildJsonObject { put("uri", "https://example.invalid/private.pdf") }).success)
        } finally {
            if (indexedSource != null) memory.listAllMemories().filter { it.sourceReference == indexedSource && it.category == com.friday.assistant.core.memory.MemoryCategory.DOCUMENT }
                .forEach { memory.deleteMemory(it.id) }
            settings.update { original }
            file.delete()
        }
    }
}
