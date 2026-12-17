package com.friday.assistant.core.diagnostics

import android.content.Context
import com.friday.assistant.core.logging.SecretRedactor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class CrashReport(
    val timestampMs: Long,
    val threadName: String,
    val exceptionType: String,
    val message: String,
    val stackTracePreview: String,
    val appVersion: String
)

/**
 * Persists the most recent uncaught crash in `noBackupFilesDir/friday_crash/last_crash.json`
 * after unconditionally scrubbing API keys, bearer tokens, and sensitive URLs via [SecretRedactor].
 */
@Singleton
class CrashReportStore internal constructor(
    private val reportFile: File
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        File(File(context.noBackupFilesDir, CRASH_DIR_NAME), CRASH_FILE_NAME)
    )

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    private val _lastCrash = MutableStateFlow<CrashReport?>(loadInternal())
    val lastCrash: StateFlow<CrashReport?> = _lastCrash.asStateFlow()

    @Synchronized
    fun recordCrash(
        threadName: String,
        throwable: Throwable,
        appVersion: String,
        knownSecrets: Collection<String> = emptyList(),
        timestampMs: Long = System.currentTimeMillis()
    ): CrashReport {
        val rawStack = StringWriter().use { sw ->
            PrintWriter(sw).use { pw ->
                throwable.printStackTrace(pw)
            }
            sw.toString()
        }
        val causeSummary = generateSequence(throwable) { it.cause }
            .take(5)
            .joinToString(" -> ") { ex ->
                val msg = ex.message.orEmpty().ifBlank { ex.javaClass.simpleName }
                "${ex.javaClass.simpleName}: $msg"
            }
        val redactedMessage = SecretRedactor.redact(
            input = causeSummary,
            knownSecrets = knownSecrets
        ).take(800)
        val fullRedactedStack = SecretRedactor.redact(
            input = rawStack,
            knownSecrets = knownSecrets
        )
        val redactedStack = if (fullRedactedStack.length <= MAX_STACK_CHARS) {
            fullRedactedStack
        } else {
            val causedByIdx = fullRedactedStack.indexOf("\nCaused by:")
            if (causedByIdx > 0) {
                val head = fullRedactedStack.take(MAX_STACK_CHARS / 2)
                val tail = fullRedactedStack.substring(causedByIdx).take(MAX_STACK_CHARS / 2)
                "$head\n... [truncated] ...$tail"
            } else {
                fullRedactedStack.take(MAX_STACK_CHARS)
            }
        }

        val report = CrashReport(
            timestampMs = timestampMs,
            threadName = threadName.ifBlank { "unknown" },
            exceptionType = throwable.javaClass.name,
            message = redactedMessage,
            stackTracePreview = redactedStack,
            appVersion = appVersion
        )

        runCatching {
            reportFile.parentFile?.mkdirs()
            reportFile.writeText(json.encodeToString(CrashReport.serializer(), report))
        }
        _lastCrash.value = report
        return report
    }

    @Synchronized
    fun load(): CrashReport? {
        val loaded = loadInternal()
        _lastCrash.value = loaded
        return loaded
    }

    @Synchronized
    fun clear() {
        runCatching {
            if (reportFile.exists()) {
                reportFile.delete()
            }
        }
        _lastCrash.value = null
    }

    private fun loadInternal(): CrashReport? {
        if (!reportFile.exists()) return null
        return runCatching {
            val raw = reportFile.readText()
            val decoded = json.decodeFromString(CrashReport.serializer(), raw)
            decoded.copy(
                message = SecretRedactor.redact(decoded.message),
                stackTracePreview = SecretRedactor.redact(decoded.stackTracePreview)
            )
        }.getOrNull()
    }

    companion object {
        private const val CRASH_DIR_NAME = "friday_crash"
        private const val CRASH_FILE_NAME = "last_crash.json"
        private const val MAX_STACK_CHARS = 3_500

        fun forFile(file: File): CrashReportStore = CrashReportStore(file)
    }
}
