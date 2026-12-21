package com.friday.assistant

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.core.content.FileProvider
import com.friday.assistant.providers.ModelRouter
import com.friday.assistant.ui.vision.VisionActivity
import com.friday.assistant.ui.vision.VisionViewModel
import com.friday.assistant.ui.vision.VisionModelClient
import java.io.File
import org.junit.Rule
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.safety.VisualBounds
import com.friday.assistant.providers.ModelRoute
import com.friday.assistant.settings.ProviderConfig
import com.friday.assistant.settings.ProviderType
import com.friday.assistant.tools.vision.OfflineOcrEngine
import com.friday.assistant.tools.vision.VisualRedactor
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class VisionUploadInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<VisionActivity>()
    @Test fun onlyReviewedMaskedPngIsSentAndPrivacyConfigurationAndRedirectsFailClosed(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, PrivacyBoundaryDependencies::class.java)
        val settings = deps.settingsRepository()
        val original = settings.settings.first()
        val repo = deps.providerRepository()
        val router = ModelRouter(repo)
        val client = VisionModelClient(router, repo, settings, deps.httpClient())
        val server = MockWebServer().apply { start() }
        val redirect = MockWebServer().apply { start() }
        val config = ProviderConfig(id = "vision_fixture_" + java.util.UUID.randomUUID(),
            name = "Local vision fixture", type = ProviderType.OPENAI_COMPATIBLE_TEXT,
            baseUrl = server.url("/v1").toString(), model = "fixture-vision",
            priority = 9999, timeoutMs = 5000)
        val file = File(context.cacheDir, "upload_review_${java.util.UUID.randomUUID()}.png")
        val image = Bitmap.createBitmap(1000, 300, Bitmap.Config.ARGB_8888)
        Canvas(image).apply {
            drawColor(Color.WHITE)
            drawText("Friday", 30f, 150f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 70f })
        }
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val draft = VisualRedactor(OfflineOcrEngine(context)).prepare(image, "en",
            listOf(VisualBounds(0, 0, 1000, 300)))
        image.recycle()
        val reviewed = draft.approveReview()
        try {
            repo.saveProvider(config, "fixture-local-key")
            settings.update { it.copy(privateMode = false, routeBindings = it.routeBindings + (ModelRoute.VISION.name to config.id),
                routeBudget = it.routeBudget.copy(localOnlyPrivacyEnforced = false, dailySpendCapUsd = 20.0, monthlySpendCapUsd = 100.0)) }
            val target = client.target()
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"choices":[{"message":{"content":"Only masked pixels are visible."}}],"usage":{"prompt_tokens":12,"completion_tokens":6}}"""))
            assertTrue(client.analyze(reviewed, "What is visible?", target).contains("masked"))
            val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertEquals("/v1/chat/completions", request.path)
            val payload = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertNull(payload["tools"])
            val content = payload["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
            val uri = content[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content
            val png = Base64.decode(uri.substringAfter(','), Base64.NO_WRAP)
            try {
                val received = BitmapFactory.decodeByteArray(png, 0, png.size)
                try {
                    assertEquals(Color.BLACK, received.getPixel(30, 30))
                    assertEquals(Color.BLACK, received.getPixel(999, 299))
                } finally { received.recycle() }
            } finally { png.fill(0) }

            settings.update { it.copy(privateMode = true) }
            try { client.analyze(reviewed, "What is visible?", target); fail("Private Mode sent an image") }
            catch (_: IllegalStateException) { }
            assertEquals(1, server.requestCount)
            settings.update { it.copy(privateMode = false, routeBudget = it.routeBudget.copy(localOnlyPrivacyEnforced = true)) }
            try { client.analyze(reviewed, "What is visible?", target); fail("Local-only mode sent an image") }
            catch (_: IllegalStateException) { }
            assertEquals(1, server.requestCount)
            settings.update { it.copy(routeBudget = it.routeBudget.copy(localOnlyPrivacyEnforced = false)) }

            repo.saveProvider(config.copy(model = "changed-vision"), null)
            try { client.analyze(reviewed, "What is visible?", target); fail("Stale target was accepted") }
            catch (_: IllegalStateException) { }
            assertEquals(1, server.requestCount)
            repo.saveProvider(config, null)
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", redirect.url("/stolen")))
            try { client.analyze(reviewed, "What is visible?", client.target()); fail("Redirect was accepted") }
            catch (_: IllegalStateException) { }
            assertEquals(2, server.requestCount)
            assertEquals(0, redirect.requestCount)

            // UI approval is consumed once and a question edit invalidates an earlier confirmation.
            lateinit var model: VisionViewModel
            compose.activityRule.scenario.onActivity { model = ViewModelProvider(it)[VisionViewModel::class.java] }
            compose.waitUntil(5000) { model.state.value.externalAllowed }
            compose.runOnIdle {
                model.select(FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file), false)
                model.prepareReview()
            }
            compose.waitUntil(15_000) { !model.state.value.busy && model.state.value.reviewPreview != null }
            compose.runOnIdle {
                val preview = model.state.value.reviewPreview!!
                model.addReviewMask(VisualBounds(0, 0, preview.width, preview.height))
            }
            compose.waitUntil(5000) { !model.state.value.busy && model.state.value.reviewFullMask }
            compose.runOnIdle { model.approveReview(); model.setQuery("What is visible?"); model.prepareExternalQuestion() }
            compose.waitUntil(5000) { model.state.value.pendingUpload != null }
            val stale = model.state.value.pendingUpload!!
            compose.onNodeWithText("Send masked image").assertExists()
            compose.runOnIdle { model.setQuery("Describe the image"); model.sendApprovedVisual(stale) }
            assertNull(model.state.value.pendingUpload)
            assertEquals(2, server.requestCount)
            compose.runOnIdle { model.prepareExternalQuestion() }
            compose.waitUntil(5000) { model.state.value.pendingUpload != null }
            compose.onNodeWithText("Cancel").performClick()
            assertEquals(2, server.requestCount)
            compose.runOnIdle { model.prepareExternalQuestion() }
            compose.waitUntil(5000) { model.state.value.pendingUpload != null }
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"choices":[{"message":{"content":"Fixture answer: the image is masked."}}]}"""))
            compose.onNodeWithText("Send masked image").performClick()
            compose.waitUntil(10_000) { !model.state.value.busy && model.state.value.result.contains("Fixture answer") }
            assertEquals(3, server.requestCount)
            assertNull(model.state.value.reviewPreview)
            compose.runOnIdle { model.sendApprovedVisual(stale) }
            assertEquals(3, server.requestCount)
        } finally {
            reviewed.close(); draft.close(); file.delete()
            repo.deleteProvider(config.id)
            router.resetHealth(config.id)
            settings.update { original }
            server.shutdown(); redirect.shutdown()
        }
    }
}
