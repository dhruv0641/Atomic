package com.friday.assistant.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrivacyWriteGateTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun modeTransitionWaitsForInFlightPersistenceAndNestedAuditsDoNotDeadlock(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) {
                temporary.newFile("gate.preferences_pb")
            })
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val writer = async {
                repo.withPrivacyWrite { snapshot ->
                    assertFalse(snapshot.privateMode)
                    entered.complete(Unit)
                    release.await()
                    repo.withPrivacyWrite { assertFalse(it.privateMode) }
                }
            }
            entered.await()
            val transition = async { repo.update { it.copy(privateMode = true) } }
            yield()
            assertFalse(transition.isCompleted)
            release.complete(Unit)
            writer.await()
            transition.await()
            repo.withPrivacyWrite { assertTrue(it.privateMode) }
        } finally { scope.cancel() }
    }
}
