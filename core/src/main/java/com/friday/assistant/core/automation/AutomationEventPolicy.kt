package com.friday.assistant.core.automation

import java.text.Normalizer

/** Small opaque checkpoints live inside the existing encrypted rule payload, without a DB schema change. */
object AutomationEventPolicy {
    private val TOKEN = Regex("[A-Za-z0-9_.:-]{1,128}")
    fun supports(trigger: AutomationTrigger) = trigger !is AutomationTrigger.Schedule &&
        trigger !is AutomationTrigger.AtTime && trigger != AutomationTrigger.Manual

    fun transition(rule: AutomationRule, token: String?, nowMs: Long, resumeAfterMs: Long):
        Pair<AutomationEventCursor, AutomationWorkReference?>? {
        if (!supports(rule.trigger) || nowMs <= 0 || nowMs < rule.eventCursor.observedAtMs ||
            (token != null && !TOKEN.matches(token))) return null
        val old = rule.eventCursor
        // Establish a fresh baseline for passive context triggers after privacy/suspension so gap events do not replay.
        // Live VoicePhrase utterances are explicit user commands spoken right now, never replayed gap events.
        val baseline = rule.trigger !is AutomationTrigger.VoicePhrase &&
            old.observedAtMs < resumeAfterMs && rule.updatedAtMs < resumeAfterMs
        if (!baseline && old.observedAtMs > 0 && token == old.token) return null
        val edge = !baseline && token != null && token != old.token
        if (edge && old.sequence == Long.MAX_VALUE) return null
        val sequence = old.sequence + if (edge) 1 else 0
        val key = if (edge) "event:${rule.revision}:$sequence" else null
        val cursor = AutomationEventCursor(token, nowMs, sequence, if (edge) nowMs else null, key)
        val ref = key?.let { AutomationWorkReference(rule.id, rule.instanceId, rule.revision, nowMs, it) }
        return cursor to ref
    }

    fun pendingMatches(rule: AutomationRule, ref: AutomationWorkReference): Boolean =
        supports(rule.trigger) && ref.ruleId == rule.id && ref.instanceId == rule.instanceId && ref.revision == rule.revision &&
            ref.eventKey != null && ref.isValid() &&
            rule.eventCursor.token != null && rule.eventCursor.pendingKey == ref.eventKey &&
            rule.eventCursor.pendingAtMs == ref.plannedAtMs

    fun normalizePhrase(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
        .lowercase(java.util.Locale.ROOT).replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim()
    fun phraseMatches(configured: String, utterance: String): Boolean =
        utterance.length <= 160 && normalizePhrase(configured) == normalizePhrase(utterance)
}

fun interface AutomationEventVerifier {
    suspend fun verify(rule: AutomationRule, reference: AutomationWorkReference): Boolean
}
