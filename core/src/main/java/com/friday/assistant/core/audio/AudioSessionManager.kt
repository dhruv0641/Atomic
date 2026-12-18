package com.friday.assistant.core.audio

import com.friday.assistant.core.logging.SafeLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

enum class AudioClientRole {
    WAKE_WORD,
    ASR_CAPTURE,
    CONVERSATION_STREAM,
    DIAGNOSTIC_PROBE
}

data class AudioSessionLease(
    val sessionId: Long,
    val role: AudioClientRole,
    val ownerTag: String,
    val acquiredAtElapsedMs: Long
)

data class AudioSessionDiagnostics(
    val activeSessionId: Long? = null,
    val activeRole: AudioClientRole? = null,
    val activeOwnerTag: String? = null,
    val totalAcquired: Long = 0L,
    val totalPreemptions: Long = 0L,
    val totalShutdownTimeouts: Long = 0L,
    val totalDeadObjectRecoveries: Long = 0L,
    val staleCallbacksDropped: Long = 0L
)

/**
 * Coordinates single-owner microphone leases across wake, ASR, conversation barge-in, and probes.
 * Guarantees unique monotonic session IDs, non-deadlocking preemption, and bounded shutdown.
 */
@Singleton
class AudioSessionManager internal constructor(
    private val clockMs: () -> Long
) {
    @Inject
    constructor() : this({ System.nanoTime() / 1_000_000L })

    private data class LeaseEntry(
        val sessionId: Long,
        val role: AudioClientRole,
        val ownerTag: String,
        val onRevoke: suspend (Long) -> Unit,
        val releasedSignal: CompletableDeferred<Unit> = CompletableDeferred()
    )

    private val stateLock = Any()
    private val acquireMutex = Mutex()
    private val nextSessionId = AtomicLong(0L)
    private val pendingReleases = ConcurrentHashMap<Long, LeaseEntry>()

    private var activeEntry: LeaseEntry? = null
    private var totalAcquired = 0L
    private var totalPreemptions = 0L
    private var totalShutdownTimeouts = 0L
    private var totalDeadObjectRecoveries = 0L
    private var staleCallbacksDropped = 0L

    private val _diagnostics = MutableStateFlow(AudioSessionDiagnostics())
    val diagnostics: StateFlow<AudioSessionDiagnostics> = _diagnostics.asStateFlow()

    suspend fun acquire(
        role: AudioClientRole,
        ownerTag: String,
        shutdownTimeoutMs: Long = DEFAULT_SHUTDOWN_TIMEOUT_MS,
        onRevoke: suspend (sessionId: Long) -> Unit
    ): AudioSessionLease = acquireMutex.withLock {
        val previous = synchronized(stateLock) {
            val prev = activeEntry
            if (prev != null) {
                activeEntry = null
                pendingReleases[prev.sessionId] = prev
                totalPreemptions++
                publishDiagnosticsLocked()
            }
            prev
        }

        if (previous != null) {
            SafeLog.d(TAG, "Preempting id=${previous.sessionId} (${previous.role}/${previous.ownerTag}) for $role/$ownerTag")
            awaitPreviousRelease(previous, shutdownTimeoutMs)
        }

        val newId = nextSessionId.incrementAndGet()
        val entry = LeaseEntry(
            sessionId = newId,
            role = role,
            ownerTag = ownerTag,
            onRevoke = onRevoke
        )
        synchronized(stateLock) {
            activeEntry = entry
            totalAcquired++
            publishDiagnosticsLocked()
        }
        SafeLog.d(TAG, "Acquired id=$newId ($role/$ownerTag)")
        AudioSessionLease(
            sessionId = newId,
            role = role,
            ownerTag = ownerTag,
            acquiredAtElapsedMs = clockMs()
        )
    }

    suspend fun revokeCurrent(shutdownTimeoutMs: Long = DEFAULT_SHUTDOWN_TIMEOUT_MS) {
        acquireMutex.withLock {
            val previous = synchronized(stateLock) {
                val prev = activeEntry
                if (prev != null) {
                    activeEntry = null
                    pendingReleases[prev.sessionId] = prev
                    publishDiagnosticsLocked()
                }
                prev
            }
            if (previous != null) {
                SafeLog.d(TAG, "Revoking id=${previous.sessionId} (${previous.role}/${previous.ownerTag})")
                awaitPreviousRelease(previous, shutdownTimeoutMs)
            }
        }
    }

    fun release(sessionId: Long) {
        var entryToComplete: LeaseEntry? = null
        synchronized(stateLock) {
            val current = activeEntry
            if (current != null && current.sessionId == sessionId) {
                activeEntry = null
                entryToComplete = current
            }
            val pending = pendingReleases.remove(sessionId)
            if (pending != null) {
                entryToComplete = pending
            }
            publishDiagnosticsLocked()
        }
        SafeLog.d(TAG, "Released id=$sessionId (completed=${entryToComplete != null})")
        entryToComplete?.releasedSignal?.complete(Unit)
    }

    fun isLeaseActive(sessionId: Long): Boolean = synchronized(stateLock) {
        activeEntry?.sessionId == sessionId
    }

    fun currentLeaseId(): Long? = synchronized(stateLock) {
        activeEntry?.sessionId
    }

    fun recordStaleCallbackDropped() {
        synchronized(stateLock) {
            staleCallbacksDropped++
            publishDiagnosticsLocked()
        }
    }

    fun recordDeadObjectRecovery() {
        synchronized(stateLock) {
            totalDeadObjectRecoveries++
            publishDiagnosticsLocked()
        }
    }

    private suspend fun awaitPreviousRelease(previous: LeaseEntry, timeoutMs: Long) {
        val boundedMs = timeoutMs.coerceAtLeast(100L)
        val completed = withTimeoutOrNull(boundedMs) {
            try {
                previous.onRevoke(previous.sessionId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                SafeLog.w(TAG, "Audio lease revoke callback error (${previous.ownerTag}): ${t.message}")
            }
            previous.releasedSignal.await()
            true
        } ?: false

        if (!completed) {
            pendingReleases.remove(previous.sessionId)
            previous.releasedSignal.complete(Unit)
            synchronized(stateLock) {
                totalShutdownTimeouts++
                publishDiagnosticsLocked()
            }
            SafeLog.w(
                TAG,
                "Audio lease shutdown timed out after ${boundedMs}ms for " +
                    "id=${previous.sessionId} (${previous.role}/${previous.ownerTag})"
            )
        }
    }

    private fun publishDiagnosticsLocked() {
        val current = activeEntry
        _diagnostics.value = AudioSessionDiagnostics(
            activeSessionId = current?.sessionId,
            activeRole = current?.role,
            activeOwnerTag = current?.ownerTag,
            totalAcquired = totalAcquired,
            totalPreemptions = totalPreemptions,
            totalShutdownTimeouts = totalShutdownTimeouts,
            totalDeadObjectRecoveries = totalDeadObjectRecoveries,
            staleCallbacksDropped = staleCallbacksDropped
        )
    }

    companion object {
        private const val TAG = "AudioSessionMgr"
        const val DEFAULT_SHUTDOWN_TIMEOUT_MS = 1_500L
    }
}
