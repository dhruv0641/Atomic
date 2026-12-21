package com.friday.assistant.core.intelligence

import java.io.Closeable

sealed interface LocalInferenceResult {
    data class Success(
        val text: String,
        val ttftMs: Long,
        val totalMs: Long,
        val estimatedTokens: Int
    ) : LocalInferenceResult

    data class Unavailable(val reason: String) : LocalInferenceResult
    data class Failed(val reason: String) : LocalInferenceResult
}

/**
 * Abstraction for on-device text LLM runtimes (LiteRT-LM CPU/GPU, future llama.cpp / NPU adapters).
 * Implementations MUST initialize off the main thread, own resources on a single executor,
 * and close each engine/conversation at most once.
 */
interface LocalInferenceBackend : Closeable {
    val backendName: String
    val isLoaded: Boolean
    val loadedModelPath: String?
    val activeBackendType: LocalBackendType?

    suspend fun load(
        modelPath: String,
        backend: LocalBackendType,
        cacheDir: String
    ): Result<Unit>

    suspend fun generate(
        prompt: String,
        systemInstruction: String = "You are Friday, a concise offline personal assistant.",
        maxOutputTokens: Int = 256
    ): LocalInferenceResult

    suspend fun unload()
}
