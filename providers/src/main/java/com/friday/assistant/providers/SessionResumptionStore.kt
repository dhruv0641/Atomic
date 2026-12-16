package com.friday.assistant.providers

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class TranscriptTurn(
    val isUser: Boolean,
    val text: String,
    val timestampMs: Long = System.currentTimeMillis()
)

data class SavedSessionHandle(
    val handle: String,
    val updatedAtMs: Long
)

/**
 * Holds short-lived session resumption tokens (Gemini Live handles are valid up to 2 hours)
 * and a rolling turn history so reconnects and cross-provider failovers preserve context.
 */
@Singleton
class SessionResumptionStore @Inject constructor() {

    private val handles = ConcurrentHashMap<String, SavedSessionHandle>()
    private val turns = ArrayList<TranscriptTurn>()

    fun putHandle(providerId: String, handle: String, nowMs: Long = System.currentTimeMillis()) {
        if (handle.isBlank()) return
        handles[providerId] = SavedSessionHandle(handle = handle, updatedAtMs = nowMs)
    }

    fun getValidHandle(providerId: String, nowMs: Long = System.currentTimeMillis()): String? {
        val saved = handles[providerId] ?: return null
        // Gemini resumption handles expire after 2h; expire proactively at 110m.
        if (nowMs - saved.updatedAtMs > HANDLE_TTL_MS) {
            handles.remove(providerId)
            return null
        }
        return saved.handle
    }

    fun clearHandle(providerId: String) {
        handles.remove(providerId)
    }

    @Synchronized
    fun appendTurn(isUser: Boolean, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val last = turns.lastOrNull()
        if (last != null && last.isUser == isUser) {
            turns[turns.lastIndex] = last.copy(text = "${last.text} $clean".trim())
        } else {
            turns.add(TranscriptTurn(isUser = isUser, text = clean))
        }
        while (turns.size > MAX_TURNS) {
            turns.removeAt(0)
        }
    }

    @Synchronized
    fun formatContextSummary(maxChars: Int = 1_600): String {
        if (turns.isEmpty()) return ""
        val joined = turns.joinToString("\n") { turn ->
            val speaker = if (turn.isUser) "User" else "Assistant"
            "$speaker: ${turn.text}"
        }
        return if (joined.length <= maxChars) joined else joined.takeLast(maxChars)
    }

    @Synchronized
    fun clearConversation() {
        turns.clear()
        handles.clear()
    }

    companion object {
        private const val HANDLE_TTL_MS = 110L * 60L * 1000L
        private const val MAX_TURNS = 16
    }
}
