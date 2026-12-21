package com.friday.assistant

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.ui.vision.ScreenCaptureService
import com.friday.assistant.ui.vision.VisionActivity
import com.friday.assistant.ui.vision.VisionViewModel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real OS consent; no shell permission grants or reusable projection tokens. */
@RunWith(AndroidJUnit4::class)
class ScreenCaptureInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<VisionActivity>()

    @Test fun cancelledConsentCapturesNothingAndOneFrameRespectsSecureWindows() {
        lateinit var model: VisionViewModel
        compose.activityRule.scenario.onActivity { model = ViewModelProvider(it)[VisionViewModel::class.java] }
        lateinit var fixture: android.widget.TextView
        compose.activityRule.scenario.onActivity {
            fixture = android.widget.TextView(it).apply {
                text = "CAPTUREFIXTURE"; textSize = 32f
                setTextColor(android.graphics.Color.BLACK)
                setBackgroundColor(android.graphics.Color.WHITE)
                gravity = android.view.Gravity.CENTER
            }
            it.addContentView(fixture, android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, 180, android.view.Gravity.BOTTOM).apply { bottomMargin = 180 })
        }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val originalFlags = automation.serviceInfo.flags
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        try {
            compose.onNodeWithText("Read screen").performScrollTo().performClick()
            clickNative("Cancel")
            compose.waitUntil(5000) { !model.state.value.busy }
            assertTrue(model.state.value.result.isEmpty())
            assertStopped()

            authorizeWholeScreen()
            compose.waitUntil(20_000) { !model.state.value.busy }
            assertEquals("Screen capture", model.state.value.sourceLabel)
            assertTrue("Resumed content missing (empty=${model.state.value.result.isEmpty()}, consent=${model.state.value.result.contains("Share your screen", true)})",
                model.state.value.result.contains("CAPTUREFIXTURE", ignoreCase = true))
            assertFalse(model.state.value.result.contains("Share your screen", ignoreCase = true))
            assertStopped()

            compose.activityRule.scenario.onActivity {
                it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                model.clear()
            }
            authorizeWholeScreen()
            compose.waitUntil(20_000) { !model.state.value.busy }
            assertEquals("Screen capture", model.state.value.sourceLabel)
            assertFalse("Secure application content must stay unreadable",
                model.state.value.result.contains("CAPTUREFIXTURE", ignoreCase = true))
            assertFalse(model.state.value.result.contains("Read images", ignoreCase = true))
            assertStopped()
        } finally {
            compose.activityRule.scenario.onActivity {
                it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                (fixture.parent as? android.view.ViewGroup)?.removeView(fixture)
                model.clear()
            }
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
        }
    }

    private fun authorizeWholeScreen() {
        compose.onNodeWithText("Read screen").performScrollTo().performClick()
        clickNative("Share one app")
        clickNative("Share entire screen")
        clickNative("Share screen")
    }

    private fun clickNative(text: String) {
        var target: AccessibilityNodeInfo? = null
        compose.waitUntil(5000) {
            target = find(InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow, text, 0)
            target != null
        }
        var clickable = target
        repeat(8) {
            val node = clickable ?: return@repeat
            if (node.isClickable) {
                assertTrue("Native consent action failed", node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                return
            }
            clickable = node.parent
        }
        fail("Consent control was not clickable")
    }

    private fun find(node: AccessibilityNodeInfo?, text: String, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 20) return null
        if (node.text?.toString() == text && node.isVisibleToUser) return node
        repeat(minOf(node.childCount, 100)) { index -> find(node.getChild(index), text, depth + 1)?.let { return it } }
        return null
    }

    @Suppress("DEPRECATION")
    private fun assertStopped() {
        compose.waitUntil(5000) {
            compose.activity.getSystemService(ActivityManager::class.java).getRunningServices(50)
                .none { it.service.className == ScreenCaptureService::class.java.name }
        }
    }
}
