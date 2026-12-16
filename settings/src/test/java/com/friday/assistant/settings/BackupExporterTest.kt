package com.friday.assistant.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BackupExporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `backup export excludes all API keys`() = runTest {
        val dir = tempFolder.newFolder("backup_test")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val settingsDs = PreferenceDataStoreFactory.create(scope = scope) { File(dir, "s.preferences_pb") }
        val providersDs = PreferenceDataStoreFactory.create(scope = scope) { File(dir, "p.preferences_pb") }

        val settingsRepo = SettingsRepository(settingsDs)
        val providerRepo = ProviderRepository(
            providersDs,
            EncryptedKeyVault(File(dir, "keys.enc"), TestAesCipher())
        )

        val secretKey = "AIzaSyTopSecretMustNeverExport9999"
        providerRepo.saveProvider(
            ProviderConfig(
                id = "g1",
                name = "Gemini",
                type = ProviderType.GEMINI_LIVE,
                baseUrl = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
                model = "gemini-4-live"
            ),
            newApiKey = secretKey
        )

        val exporter = BackupExporter(settingsRepo, providerRepo)
        val jsonOut = exporter.exportJson()

        assertTrue(jsonOut.contains("Gemini"))
        assertTrue(jsonOut.contains("gemini-4-live"))
        assertTrue(jsonOut.contains("\"keysExcluded\": true"))
        assertFalse(jsonOut.contains(secretKey))
        scope.cancel()
    }
}
