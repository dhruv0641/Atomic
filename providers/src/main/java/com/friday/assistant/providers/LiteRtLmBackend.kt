package com.friday.assistant.providers

import android.os.SystemClock
import com.friday.assistant.core.intelligence.*
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LiteRT-LM on-device text LLM backend (P8-3).
 * - Owns Engine and Conversation on a single background executor.
 * - Closes conversation before engine, each exactly once.
 * - Never bundles weights or initializes on the main thread.
 */
@Singleton
class LiteRtLmBackend @Inject constructor(
    private val capabilityProbe: DeviceCapabilityProbe
) : LocalInferenceBackend {

    override val backendName: String = "litert-lm"

    private val governor = ResourceGovernor()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "friday-litert-lm").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutex = Mutex()

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    @Volatile private var loadedPath: String? = null
    @Volatile private var activeBackend: LocalBackendType? = null
    @Volatile private var busy = false
    @Volatile private var lastUsedMs = 0L

    override val isLoaded: Boolean get() = engine != null && loadedPath != null
    override val loadedModelPath: String? get() = loadedPath
    override val activeBackendType: LocalBackendType? get() = activeBackend

    override suspend fun load(
        modelPath: String,
        backend: LocalBackendType,
        cacheDir: String
    ): Result<Unit> = withContext(dispatcher) {
        mutex.withLock {
            val pathError = LocalModelCatalog.validateLocalModelPath(modelPath)
            if (pathError != null) return@withLock Result.failure(IllegalArgumentException(pathError))
            val modelFile = File(modelPath)
            if (!modelFile.isFile || !modelFile.canRead()) {
                return@withLock Result.failure(IllegalStateException("Model file not found or unreadable at $modelPath"))
            }
            if (loadedPath == modelPath && engine != null) {
                return@withLock Result.success(Unit)
            }

            val hw = capabilityProbe.snapshot()
            val spec = LocalModelCatalog.entries.firstOrNull { modelFile.name.equals(it.fileName, ignoreCase = true) }
                ?: LocalModelSpec(
                    id = modelFile.nameWithoutExtension,
                    displayName = modelFile.name,
                    repository = "local",
                    fileName = modelFile.name,
                    role = LocalModelRole.ROUTER,
                    format = "litertlm",
                    approxSizeMb = (modelFile.length() / (1024L * 1024L)).coerceAtLeast(1L),
                    minAvailableRamMb = 1_500L,
                    recommendedRamMb = 2_500L,
                    supportedBackends = listOf(LocalBackendType.CPU, LocalBackendType.GPU)
                )
            val decision = governor.evaluateLoad(spec, hw, backend)
            if (!decision.allowed) {
                return@withLock Result.failure(IllegalStateException(decision.reason))
            }

            releaseLocked()
            val selectedBackend = if (decision.recommendedBackend == LocalBackendType.GPU) {
                Backend.GPU()
            } else {
                Backend.CPU()
            }
            try {
                val config = EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = selectedBackend,
                    cacheDir = cacheDir
                )
                val initialized = Engine(config)
                initialized.initialize()
                engine = initialized
                loadedPath = modelFile.absolutePath
                activeBackend = decision.recommendedBackend
                lastUsedMs = System.currentTimeMillis()
                Result.success(Unit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                releaseLocked()
                Result.failure(error)
            }
        }
    }

    override suspend fun generate(
        prompt: String,
        systemInstruction: String,
        maxOutputTokens: Int
    ): LocalInferenceResult = withContext(dispatcher) {
        mutex.withLock {
            val activeEngine = engine ?: return@withLock LocalInferenceResult.Unavailable("No local model loaded.")
            val hw = capabilityProbe.snapshot()
            if (governor.shouldUnload(hw, idleMs = 0L)) {
                releaseLocked()
                return@withLock LocalInferenceResult.Unavailable("Local model unloaded due to thermal, memory, or battery limits.")
            }
            busy = true
            try {
                // Start a clean single-turn conversation for deterministic routing/QA calls.
                conversation?.close()
                conversation = null
                val conv = activeEngine.createConversation(
                    ConversationConfig(systemInstruction = Contents.of(systemInstruction))
                )
                conversation = conv

                val startMs = SystemClock.elapsedRealtime()
                var ttftMs = -1L
                val builder = StringBuilder()
                conv.sendMessageAsync(prompt).collect { chunk ->
                    if (ttftMs < 0L) ttftMs = SystemClock.elapsedRealtime() - startMs
                    builder.append(chunk.toString())
                }
                val totalMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                lastUsedMs = System.currentTimeMillis()
                val text = builder.toString()
                val approxTokens = (text.length / 4).coerceAtLeast(1)
                LocalInferenceResult.Success(
                    text = text,
                    ttftMs = if (ttftMs < 0L) totalMs else ttftMs,
                    totalMs = totalMs,
                    estimatedTokens = approxTokens
                )
            } catch (cancelled: CancellationException) {
                runCatching { conversation?.cancelProcess() }
                throw cancelled
            } catch (error: Exception) {
                LocalInferenceResult.Failed(error.message ?: "Local inference failed.")
            } finally {
                busy = false
                conversation?.close()
                conversation = null
            }
        }
    }

    suspend fun unloadIfNeeded() = withContext(dispatcher) {
        if (!isLoaded) return@withContext
        val idleMs = (System.currentTimeMillis() - lastUsedMs).coerceAtLeast(0L)
        if (governor.shouldUnload(capabilityProbe.snapshot(), idleMs)) {
            unload()
        }
    }

    override suspend fun unload() = withContext(dispatcher) {
        mutex.withLock { releaseLocked() }
    }

    private suspend fun releaseLocked() {
        loadedPath = null
        activeBackend = null
        while (busy) {
            runCatching { conversation?.cancelProcess() }
            delay(50)
        }
        runCatching { conversation?.close() }
        conversation = null
        runCatching { engine?.close() }
        engine = null
    }

    override fun close() {
        scope.launch {
            mutex.withLock { releaseLocked() }
            executor.shutdown()
        }.invokeOnCompletion { scope.cancel() }
    }
}
