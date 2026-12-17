package com.friday.assistant.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProviderRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `two providers and encrypted keys survive simulated restart without plaintext on disk`() = runTest {
        val rootDir = tempFolder.newFolder("friday_no_backup")
        val dsFile = File(rootDir, "providers.preferences_pb")
        val vaultFile = File(rootDir, "provider_keys.enc")
        val cipher = TestAesCipher()

        val geminiKey = "AIzaSySecretGeminiKey987654321"
        val openAiKey = "sk-proj-SecretOpenAiKey123456789"

        // First process lifecycle
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ds1 = PreferenceDataStoreFactory.create(scope = scope1) { dsFile }
        val repo1 = ProviderRepository(ds1, EncryptedKeyVault(vaultFile, cipher))

        val gemini = ProviderConfig(
            id = "prov-1",
            name = "Gemini Primary",
            type = ProviderType.GEMINI_LIVE,
            baseUrl = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$geminiKey",
            model = "gemini-4-live",
            priority = 1
        )
        val openAi = ProviderConfig(
            id = "prov-2",
            name = "OpenAI Backup",
            type = ProviderType.OPENAI_REALTIME,
            baseUrl = "wss://api.openai.com/v1/realtime",
            model = "gpt-realtime-2.1",
            priority = 2
        )

        repo1.saveProvider(gemini, geminiKey)
        repo1.saveProvider(openAi, openAiKey)

        // Verify disk files do NOT contain plaintext API keys
        val vaultRaw = vaultFile.readBytes().decodeToString()
        val dsRaw = dsFile.readBytes().decodeToString()
        assertFalse(vaultRaw.contains(geminiKey))
        assertFalse(vaultRaw.contains(openAiKey))
        assertFalse(dsRaw.contains(geminiKey))
        assertFalse(dsRaw.contains(openAiKey))
        scope1.cancel()

        // Second process lifecycle (simulates force-stop + app restart)
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ds2 = PreferenceDataStoreFactory.create(scope = scope2) { dsFile }
        val repo2 = ProviderRepository(ds2, EncryptedKeyVault(vaultFile, cipher))

        val restored = repo2.providers.first()
        assertEquals(2, restored.size)
        assertEquals("Gemini Primary", restored[0].config.name)
        assertEquals("gemini-4-live", restored[0].config.model)
        assertTrue(restored[0].hasApiKey)
        assertEquals("••••4321", restored[0].maskedKey)

        assertEquals("OpenAI Backup", restored[1].config.name)
        assertEquals("gpt-realtime-2.1", restored[1].config.model)
        assertTrue(restored[1].hasApiKey)
        assertEquals("••••6789", restored[1].maskedKey)

        assertEquals(geminiKey, repo2.getDecryptedApiKey("prov-1"))
        assertEquals(openAiKey, repo2.getDecryptedApiKey("prov-2"))
        scope2.cancel()
    }

    @Test
    fun `primary and fallback priority selection reorders cleanly without duplicates`() = runTest {
        val rootDir = tempFolder.newFolder("friday_priority")
        val dsFile = File(rootDir, "providers.preferences_pb")
        val vaultFile = File(rootDir, "provider_keys.enc")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val ds = PreferenceDataStoreFactory.create(scope = scope) { dsFile }
            val repo = ProviderRepository(ds, EncryptedKeyVault(vaultFile, TestAesCipher()))

            val gemini = ProviderConfig(
                id = "g1",
                name = "Gemini Text",
                type = ProviderType.GEMINI_TEXT,
                baseUrl = ProviderType.GEMINI_TEXT.defaultBaseUrl,
                model = ProviderType.GEMINI_TEXT.defaultModel,
                priority = 1
            )
            val nvidia = ProviderConfig(
                id = "nv1",
                name = "NVIDIA NIM",
                type = ProviderType.NVIDIA_NIM,
                baseUrl = ProviderType.NVIDIA_NIM.defaultBaseUrl,
                model = ProviderType.NVIDIA_NIM.defaultModel,
                priority = 1 // Saving another provider as Primary should shift Gemini to Fallback #1
            )

            repo.saveProvider(gemini, "AIzaSyGeminiKey123456")
            repo.saveProvider(nvidia, "nvapi-NvidiaTestKey123456")

            val afterSave = repo.providerConfigs.first()
            assertEquals(listOf("nv1", "g1"), afterSave.map { it.id })
            assertEquals(listOf(1, 2), afterSave.map { it.priority })

            // Flip Gemini back to Primary via quick priority action
            repo.setProviderPriorityRole("g1", 1)
            val afterFlip = repo.providerConfigs.first()
            assertEquals(listOf("g1", "nv1"), afterFlip.map { it.id })
            assertEquals(listOf(1, 2), afterFlip.map { it.priority })
            assertTrue(ProviderType.NVIDIA_NIM.isRestTextProvider)
            assertTrue(ProviderType.GEMINI_TEXT.isRestTextProvider)
        } finally {
            scope.cancel()
        }
    }
}
