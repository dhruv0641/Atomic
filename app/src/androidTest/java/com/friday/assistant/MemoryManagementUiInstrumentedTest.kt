package com.friday.assistant

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.memory.MemoryCategory
import com.friday.assistant.core.memory.MemoryItem
import com.friday.assistant.core.memory.MemoryStore
import com.friday.assistant.core.memory.NoOpMemoryStore
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.ui.memory.MemoryScreen
import com.friday.assistant.ui.memory.MemoryViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class MemoryManagementUiInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun retentionCategorySearchAndPrivateExportControlsWork(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "memory_ui_${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) {
            File(directory, "settings.preferences_pb")
        })
        val memory = object : MemoryStore by NoOpMemoryStore {
            override fun observeAllMemories() = flowOf(listOf(
                MemoryItem(id = 1, key = "tea", content = "Likes Gujarati tea",
                    category = MemoryCategory.PROFILE, sourceReference = "manual:test")))
        }
        val store = ViewModelStore()
        lateinit var vm: MemoryViewModel
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            vm = MemoryViewModel(memory, settings)
            store.put("memory", vm)
        }
        try {
            compose.setContent { MaterialTheme { MemoryScreen(vm) } }
            compose.onNodeWithText("30 days").performClick()
            compose.waitUntil(5000) { runBlocking { settings.settings.first().memoryRetentionDays == 30 } }
            compose.onNodeWithText("30 days").assertIsSelected()
            compose.onNodeWithText("Likes Gujarati tea").assertExists()
            compose.onNodeWithText("Search facts, preferences, aliases, routines...").performTextInput("unmatched")
            compose.onNodeWithText("No matching memories").assertExists()
            compose.onNodeWithText("unmatched").performTextClearance()
            compose.runOnIdle { vm.selectCategory(MemoryCategory.PROFILE) }
            compose.onNodeWithText("Likes Gujarati tea").assertExists()
            compose.runOnIdle { vm.selectCategory(MemoryCategory.TASK) }
            compose.onNodeWithText("No matching memories").assertExists()
            compose.onNodeWithText(" Add").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
            compose.onNodeWithText("Fact / preference / routine").performTextInput("Temporary private draft")
            settings.update { it.copy(privateMode = true) }
            compose.waitUntil(5000) { vm.uiState.value.privateMode }
            compose.onNodeWithText("Temporary private draft").assertDoesNotExist()
            compose.onNodeWithText("Export JSON").assertIsNotEnabled()
            compose.onNodeWithText("90 days").assertIsNotEnabled()
        } finally {
            compose.runOnIdle { store.clear() }
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }
}
