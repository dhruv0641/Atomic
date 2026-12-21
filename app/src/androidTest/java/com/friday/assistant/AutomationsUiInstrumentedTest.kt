package com.friday.assistant

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.settings.FridaySettings
import com.friday.assistant.ui.automations.AutomationsActivity
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AutomationsUiInstrumentedTest {
    @get:Rule val composeRule = createAndroidComposeRule<AutomationsActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var originalSettings: FridaySettings? = null
    private val existingRuleIds = mutableSetOf<String>()

    @Before fun setUp(): Unit = runBlocking {
        val privacy = EntryPointAccessors.fromApplication(context, PrivacyBoundaryDependencies::class.java)
        originalSettings = privacy.settingsRepository().settings.first()
        privacy.settingsRepository().update { it.copy(privateMode = false, automationsSuspended = false) }
        existingRuleIds += privacy.automationStore().observeRules().first().map { it.id }
    }

    @After fun tearDown(): Unit = runBlocking {
        val privacy = EntryPointAccessors.fromApplication(context, PrivacyBoundaryDependencies::class.java)
        privacy.settingsRepository().update { it.copy(privateMode = false, automationsSuspended = false) }
        val store = privacy.automationStore()
        store.observeRules().first()
            .filter { it.id !in existingRuleIds }
            .forEach { store.deleteRule(it.id, it.instanceId, it.revision) }
        originalSettings?.let { privacy.settingsRepository().restoreSettings(it) }
    }

    @Test fun createPreviewSaveSuspendHistoryAndPrivateModeControlsWork() {
        val phrase = "Every weekday at 7:30 am give me a morning briefing"
        composeRule.onNodeWithTag("automation_nl_input").performTextInput(phrase)
        composeRule.onNodeWithTag("automation_preview_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("automation_preview_card").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Preview: Morning briefing", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("automation_save_draft_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking {
                val privacy = EntryPointAccessors.fromApplication(context, PrivacyBoundaryDependencies::class.java)
                privacy.automationStore().observeRules().first().any { it.id !in existingRuleIds }
            }
        }

        // Verify saved draft starts disabled.
        val savedRule = runBlocking {
            val privacy = EntryPointAccessors.fromApplication(context, PrivacyBoundaryDependencies::class.java)
            privacy.automationStore().observeRules().first().first { it.id !in existingRuleIds }
        }
        assertFalse(savedRule.enabled)
        assertEquals("Morning briefing", savedRule.title)

        // Emergency stop suspension toggle.
        composeRule.onNodeWithTag("automations_suspend_toggle").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("All automations suspended").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("automations_suspend_toggle").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("All automations suspended").fetchSemanticsNodes().isEmpty()
        }

        // Expand execution history.
        composeRule.onAllNodesWithText("History").onFirst().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("No executions recorded yet.").fetchSemanticsNodes().isNotEmpty()
        }

        // Private Mode locks down creation input.
        runBlocking {
            val privacy = EntryPointAccessors.fromApplication(context, PrivacyBoundaryDependencies::class.java)
            privacy.settingsRepository().update { it.copy(privateMode = true) }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Private Mode active").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("automation_nl_input").assertIsNotEnabled()
    }
}
