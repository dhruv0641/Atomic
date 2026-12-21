package com.friday.assistant.voice

/**
 * Tracks multi-turn conversational continuity, active entity references, corrections,
 * silent turns, and adaptive listening windows (§8.5 / P2-7).
 */
class ConversationContextTracker(
    private val maxHistoryTurns: Int = 20
) {
    data class TurnRecord(
        val isUser: Boolean,
        val text: String,
        val timestampMs: Long = System.currentTimeMillis(),
        val personRef: String? = null,
        val appRef: String? = null,
        val documentRef: String? = null,
        val listChoices: List<String> = emptyList(),
        val actionSummary: String? = null
    )

    sealed interface FollowUpResolution {
        data class ResolvedUtterance(
            val rewrittenPrompt: String,
            val originalUtterance: String,
            val resolvedNote: String? = null
        ) : FollowUpResolution

        data class CancelActiveAndSwitch(
            val newPrompt: String?,
            val originalUtterance: String
        ) : FollowUpResolution

        data class NeedsClarification(
            val question: String,
            val originalUtterance: String
        ) : FollowUpResolution
    }

    private val lock = Any()
    private val turns = ArrayDeque<TurnRecord>()
    private var lastPerson: String? = null
    private var lastApp: String? = null
    private var lastDocument: String? = null
    private var lastListChoices: List<String> = emptyList()
    private var lastActionPrompt: String? = null
    private var consecutiveSilentTurns: Int = 0

    fun recordTurn(
        isUser: Boolean,
        text: String,
        personRef: String? = null,
        appRef: String? = null,
        documentRef: String? = null,
        listChoices: List<String> = emptyList(),
        actionSummary: String? = null
    ) = synchronized(lock) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (isUser) {
            consecutiveSilentTurns = 0
        }
        val inferredPerson = personRef ?: extractPersonHint(clean)
        val inferredApp = appRef ?: extractAppHint(clean)
        val inferredDoc = documentRef ?: extractDocumentHint(clean)
        if (!inferredPerson.isNullOrBlank()) lastPerson = inferredPerson
        if (!inferredApp.isNullOrBlank()) lastApp = inferredApp
        if (!inferredDoc.isNullOrBlank()) lastDocument = inferredDoc
        if (listChoices.isNotEmpty()) lastListChoices = listChoices
        if (!actionSummary.isNullOrBlank()) {
            lastActionPrompt = actionSummary
        } else if (isUser && !isReferenceOnlyFollowUp(clean)) {
            lastActionPrompt = clean
        }

        if (turns.size >= maxHistoryTurns) turns.removeFirst()
        turns.addLast(
            TurnRecord(
                isUser = isUser,
                text = clean,
                personRef = inferredPerson,
                appRef = inferredApp,
                documentRef = inferredDoc,
                listChoices = listChoices,
                actionSummary = actionSummary
            )
        )
    }

    fun recordSilentTurn(): Int = synchronized(lock) {
        consecutiveSilentTurns++
        consecutiveSilentTurns
    }

    fun resetSilentTurns() = synchronized(lock) {
        consecutiveSilentTurns = 0
    }

    fun clear() = synchronized(lock) {
        turns.clear()
        lastPerson = null
        lastApp = null
        lastDocument = null
        lastListChoices = emptyList()
        lastActionPrompt = null
        consecutiveSilentTurns = 0
    }

    fun snapshotSummary(): String = synchronized(lock) {
        buildString {
            lastPerson?.let { append("recent_person=$it; ") }
            lastApp?.let { append("recent_app=$it; ") }
            lastDocument?.let { append("recent_document=$it; ") }
            if (lastListChoices.isNotEmpty()) {
                append("recent_choices=${lastListChoices.joinToString(" | ")}; ")
            }
            lastActionPrompt?.let { append("recent_action=$it") }
        }.trim()
    }

    /**
     * Computes an adaptive conversation window (ms) based on user setting, active confirmation/list state,
     * and silent turn count.
     */
    fun computeAdaptiveWindowMs(
        baseWindowMs: Long,
        hasPendingChoicesOrConfirmation: Boolean,
        multiStepActive: Boolean
    ): Long = synchronized(lock) {
        val clampedBase = baseWindowMs.coerceIn(5_000L, 45_000L)
        when {
            hasPendingChoicesOrConfirmation -> (clampedBase + 8_000L).coerceAtMost(45_000L)
            multiStepActive -> (clampedBase + 5_000L).coerceAtMost(45_000L)
            consecutiveSilentTurns >= 1 -> (clampedBase * 0.6f).toLong().coerceAtLeast(4_000L)
            else -> clampedBase
        }
    }

    /**
     * Resolves conversational follow-ups, ordinal picks, corrections, and cancel-and-switch utterances.
     */
    fun resolveFollowUp(utterance: String): FollowUpResolution = synchronized(lock) {
        val clean = utterance.trim()
        val norm = clean.lowercase()

        // 1. Mid-turn cancel-and-switch: "Cancel that and open WhatsApp"
        val cancelSwitchMatch = Regex(
            "^(?:cancel|stop|never mind|forget)\\s+(?:that|it|this)(?:\\s*(?:,|and|instead)\\s*(.+))?$",
            RegexOption.IGNORE_CASE
        ).find(clean)
        if (cancelSwitchMatch != null) {
            val nextCmd = cancelSwitchMatch.groupValues[1].trim().takeIf { it.isNotEmpty() }
            return@synchronized FollowUpResolution.CancelActiveAndSwitch(
                newPrompt = nextCmd,
                originalUtterance = clean
            )
        }

        // 2. Ordinal choice references: "the second one", "change the second one", "pick the first one"
        val ordinalIndex = when {
            norm.contains("first one") || norm == "first" || norm == "the first" -> 0
            norm.contains("second one") || norm == "second" || norm == "the second" -> 1
            norm.contains("third one") || norm == "third" || norm == "the third" -> 2
            norm.contains("other document") || norm.contains("other one") ->
                if (lastListChoices.size == 2) 1 else -1
            else -> null
        }
        if (ordinalIndex != null) {
            if (ordinalIndex >= 0 && ordinalIndex < lastListChoices.size) {
                val chosen = lastListChoices[ordinalIndex]
                lastDocument = chosen
                return@synchronized FollowUpResolution.ResolvedUtterance(
                    rewrittenPrompt = "$clean (referring to '$chosen')",
                    originalUtterance = clean,
                    resolvedNote = "Resolved option: $chosen"
                )
            } else {
                return@synchronized FollowUpResolution.NeedsClarification(
                    question = "Which item are you referring to? Please name it.",
                    originalUtterance = clean
                )
            }
        }

        // 3. Repeat/temporal modification: "Do the same for tomorrow"
        if (norm.startsWith("do the same") || norm.startsWith("same for ") || norm.startsWith("repeat that")) {
            val prior = lastActionPrompt
            return@synchronized if (!prior.isNullOrBlank()) {
                val suffix = clean.removePrefix("do the same").removePrefix("Do the same").trim()
                val rewritten = if (suffix.isNotEmpty()) "$prior $suffix" else prior
                FollowUpResolution.ResolvedUtterance(
                    rewrittenPrompt = rewritten.trim(),
                    originalUtterance = clean,
                    resolvedNote = "Repeating prior intent: $prior"
                )
            } else {
                FollowUpResolution.NeedsClarification(
                    question = "What previous action would you like me to repeat?",
                    originalUtterance = clean
                )
            }
        }

        // 4. Pronoun / recipient replacement: "Send it to him instead"
        if (Regex("\\b(him|her|them)\\b").containsMatchIn(norm)) {
            val person = lastPerson
            if (!person.isNullOrBlank()) {
                val rewritten = clean.replace(Regex("\\b(him|her|them)\\b", RegexOption.IGNORE_CASE), person)
                return@synchronized FollowUpResolution.ResolvedUtterance(
                    rewrittenPrompt = if (lastActionPrompt != null && norm.contains("it")) {
                        "$rewritten (context: $lastActionPrompt)"
                    } else {
                        rewritten
                    },
                    originalUtterance = clean,
                    resolvedNote = "Resolved person: $person"
                )
            }
            return@synchronized FollowUpResolution.NeedsClarification(
                question = "Who should I send that to?",
                originalUtterance = clean
            )
        }

        // 5. Inline correction: "No, I meant ...", "Wait, make it ..."
        val correctionMatch = Regex(
            "^(?:no[,\\s]+i meant|actually[,\\s]+|wait[,\\s]+)(.+)$",
            RegexOption.IGNORE_CASE
        ).find(clean)
        if (correctionMatch != null) {
            val correctionBody = correctionMatch.groupValues[1].trim()
            val prior = lastActionPrompt
            val rewritten = if (!prior.isNullOrBlank()) {
                "Update previous request ($prior): $correctionBody"
            } else {
                correctionBody
            }
            return@synchronized FollowUpResolution.ResolvedUtterance(
                rewrittenPrompt = rewritten,
                originalUtterance = clean,
                resolvedNote = "Applied correction"
            )
        }

        // 6. Simple continuation: "continue", "go on"
        if (norm in setOf("continue", "go on", "go ahead", "keep going")) {
            val prior = lastActionPrompt
            val rewritten = if (!prior.isNullOrBlank()) "Continue with: $prior" else clean
            return@synchronized FollowUpResolution.ResolvedUtterance(
                rewrittenPrompt = rewritten,
                originalUtterance = clean
            )
        }

        FollowUpResolution.ResolvedUtterance(
            rewrittenPrompt = clean,
            originalUtterance = clean
        )
    }

    private fun isReferenceOnlyFollowUp(text: String): Boolean {
        val norm = text.lowercase()
        return norm.startsWith("do the same") ||
            norm.contains("second one") ||
            norm.contains("first one") ||
            Regex("\\b(him|her|them)\\b").containsMatchIn(norm)
    }

    private fun extractPersonHint(text: String): String? {
        val match = Regex(
            "\\b(?:call|message|text|email|mail|to)\\s+([A-Z][a-zA-Z]{1,24}(?:\\s+[A-Z][a-zA-Z]{1,24})?)\\b"
        ).find(text) ?: return null
        val candidate = match.groupValues[1].trim()
        val blocked = setOf("Tomorrow", "Today", "WhatsApp", "Instagram", "Facebook", "Friday", "Gmail")
        return candidate.takeUnless { it in blocked }
    }

    private fun extractAppHint(text: String): String? {
        val lower = text.lowercase()
        return listOf("whatsapp", "instagram", "facebook", "gmail", "youtube", "maps", "spotify", "settings")
            .firstOrNull { lower.contains(it) }
    }

    private fun extractDocumentHint(text: String): String? {
        val match = Regex("([\\w\\- ]+\\.pdf|\\b(?:internship certificate|project report|resume|invoice)\\b)", RegexOption.IGNORE_CASE)
            .find(text)
        return match?.value?.trim()
    }
}
