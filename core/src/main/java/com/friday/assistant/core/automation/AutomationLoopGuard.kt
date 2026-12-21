package com.friday.assistant.core.automation

import java.util.ArrayDeque
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Coroutine marker preventing nested/re-entrant automation execution chains. */
class AutomationExecutionMarker(val depth: Int, val originRuleId: String) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AutomationExecutionMarker>
}

data class AutomationBurstLimits(
    val globalMaxPerMinute: Int = 12,
    val ruleMaxPerHour: Int = 4,
    val maxChainDepth: Int = 1,
    val batteryHysteresisPercent: Int = 3
)

/**
 * Thread-safe loop prevention & rate-limit guard for background automations.
 * Protects against oscillating event triggers, misconfigured bursts, and re-entrant chains.
 */
class AutomationLoopGuard(
    private val limits: AutomationBurstLimits = AutomationBurstLimits()
) {
    private val globalHistory = ArrayDeque<Long>()
    private val perRuleHistory = mutableMapOf<String, ArrayDeque<Long>>()

    @Synchronized
    fun tryAcquire(ruleId: String, nowMs: Long, currentDepth: Int = 0): String? {
        if (currentDepth >= limits.maxChainDepth) return "LOOP_REENTRANCY_BLOCKED"
        prune(nowMs)
        val ruleQueue = perRuleHistory.getOrPut(ruleId) { ArrayDeque() }
        if (ruleQueue.size >= limits.ruleMaxPerHour) return "RULE_RATE_LIMITED"
        if (globalHistory.size >= limits.globalMaxPerMinute) return "GLOBAL_RATE_LIMITED"
        globalHistory.addLast(nowMs)
        ruleQueue.addLast(nowMs)
        return null
    }

    @Synchronized
    private fun prune(nowMs: Long) {
        val minuteAgo = nowMs - 60_000L
        while (globalHistory.isNotEmpty() && (globalHistory.first() < minuteAgo || globalHistory.first() > nowMs)) {
            globalHistory.removeFirst()
        }
        val hourAgo = nowMs - 3_600_000L
        val iterator = perRuleHistory.entries.iterator()
        while (iterator.hasNext()) {
            val queue = iterator.next().value
            while (queue.isNotEmpty() && (queue.first() < hourAgo || queue.first() > nowMs)) {
                queue.removeFirst()
            }
            if (queue.isEmpty()) iterator.remove()
        }
    }

    /**
     * Hysteresis helper for battery triggers so 19% -> 20% -> 19% jitter does not storm.
     * Once latched as "battery_low", it clears only after rising above threshold + hysteresis.
     */
    fun batteryLowToken(
        percent: Int,
        thresholdPercent: Int,
        currentlyLow: Boolean
    ): String? {
        if (percent !in 0..100) return null
        return if (currentlyLow) {
            val release = (thresholdPercent + limits.batteryHysteresisPercent).coerceAtMost(100)
            if (percent >= release) null else "battery_low"
        } else {
            if (percent < thresholdPercent) "battery_low" else null
        }
    }
}
