package com.friday.assistant

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.friday.assistant.system.FridaySystemEntryPoint
import com.friday.assistant.ui.vision.VisionActivity
import com.friday.assistant.ui.vision.VisionViewModel
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class VisionUiInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<VisionActivity>()

    @Test fun capturedImageIsReleasedAndResultsClearOnBackground() {
        lateinit var model: VisionViewModel
        compose.activityRule.scenario.onActivity { model = ViewModelProvider(it)[VisionViewModel::class.java] }
        val bitmap = Bitmap.createBitmap(1400, 300, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.WHITE)
            drawText("Friday camera test", 50f, 170f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK; textSize = 80f
            })
        }
        compose.runOnIdle { model.analyzeCapture(bitmap, barcode = false) }
        compose.waitUntil(15_000) { !model.state.value.busy && model.state.value.result.isNotBlank() }
        assertTrue(model.state.value.result.contains("Friday", ignoreCase = true))
        assertTrue("Captured bitmap must be released", bitmap.isRecycled)
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertTrue(model.state.value.result.isEmpty())
        assertNull(model.state.value.uri)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("Choose image").assertExists()
        assertTrue(model.state.value.result.isEmpty())
    }

    @Test fun immediateCancellationReleasesImageAndStaleScreenConsentIsIgnored() {
        lateinit var model: VisionViewModel
        compose.activityRule.scenario.onActivity { model = ViewModelProvider(it)[VisionViewModel::class.java] }
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        compose.runOnIdle {
            model.analyzeCapture(bitmap, barcode = false)
            model.clear()
            val token = model.beginScreenConsent()
            model.clear()
            model.acceptScreenConsent(token, android.content.Intent())
        }
        compose.waitUntil(5000) { bitmap.isRecycled }
        assertFalse(model.state.value.busy)
        assertTrue(model.state.value.result.isEmpty())
        compose.runOnIdle { model.beginScreenConsent() }
        compose.activityRule.scenario.recreate()
        assertFalse("Recreation must cancel an unresumable consent request", model.state.value.busy)
        val service = compose.activity.packageManager.getServiceInfo(android.content.ComponentName(
            compose.activity, com.friday.assistant.ui.vision.ScreenCaptureService::class.java), 0)
        assertFalse(service.exported)
        assertEquals(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION, service.foregroundServiceType)
    }

    @Test fun maskedPreviewCanOnlyGainMasksAndPrivacyTransitionClearsApproval(): Unit = runBlocking {
        val activity = compose.activity
        val settings = EntryPointAccessors.fromApplication(activity.applicationContext,
            FridaySystemEntryPoint::class.java).settingsRepository()
        val original = settings.settings.first()
        lateinit var model: VisionViewModel
        compose.activityRule.scenario.onActivity { model = ViewModelProvider(it)[VisionViewModel::class.java] }
        val file = File(activity.cacheDir, "review_${java.util.UUID.randomUUID()}.png")
        val bitmap = Bitmap.createBitmap(1400, 300, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.WHITE)
            drawText("Welcome Friday", 50f, 170f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK; textSize = 80f
            })
        }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        try {
            settings.update { it.copy(privateMode = false) }
            compose.waitUntil(5000) { !model.state.value.privateMode }
            compose.runOnIdle { model.select(FileProvider.getUriForFile(activity,
                activity.packageName + ".fileprovider", file), pdf = false); model.prepareReview() }
            compose.waitUntil(15_000) { !model.state.value.busy && model.state.value.reviewPreview != null }
            val initialDigest = model.state.value.reviewDigest
            compose.onNodeWithText("Mask whole image").performScrollTo().performClick()
            compose.waitUntil(5000) { !model.state.value.busy && model.state.value.reviewFullMask }
            assertNotEquals(initialDigest, model.state.value.reviewDigest)
            compose.onNodeWithText("Approve masked image").performScrollTo().performClick()
            assertTrue(model.state.value.reviewApproved)
            settings.update { it.copy(privateMode = true) }
            compose.waitUntil(5000) { model.state.value.privateMode && model.state.value.reviewPreview == null }
            assertFalse(model.state.value.reviewApproved)
            assertNull(model.state.value.reviewDigest)
        } finally { settings.update { original }; file.delete() }
    }

    @Test fun privacyTransitionClearsSourceAndDisablesDocumentIndexing(): Unit = runBlocking {
        val activity = compose.activity
        val deps = EntryPointAccessors.fromApplication(activity.applicationContext, FridaySystemEntryPoint::class.java)
        val settings = deps.settingsRepository()
        val original = settings.settings.first()
        lateinit var model: VisionViewModel
        compose.activityRule.scenario.onActivity { model = ViewModelProvider(it)[VisionViewModel::class.java] }
        val file = File(activity.cacheDir, "vision_privacy_${java.util.UUID.randomUUID()}.pdf").apply { writeText("fixture") }
        val uri = FileProvider.getUriForFile(activity, activity.packageName + ".fileprovider", file)
        try {
            settings.update { it.copy(privateMode = false) }
            compose.waitUntil(5000) { !model.state.value.privateMode }
            compose.runOnIdle { model.select(uri, pdf = true) }
            assertNotNull(model.state.value.uri)
            settings.update { it.copy(privateMode = true) }
            compose.waitUntil(5000) { model.state.value.privateMode && model.state.value.uri == null }
            compose.runOnIdle { model.select(uri, pdf = true) }
            compose.onNodeWithText("Index document").performScrollTo().assertIsNotEnabled()
        } finally {
            settings.update { original }
            file.delete()
        }
    }
}
