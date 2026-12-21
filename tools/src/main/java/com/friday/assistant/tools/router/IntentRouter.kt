package com.friday.assistant.tools.router

import com.friday.assistant.core.intelligence.LocalIntentDomain
import com.friday.assistant.core.intelligence.LocalSemanticRouter
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.CapabilityRegistry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

enum class IntentLayer {
    LAYER_1_IMMEDIATE_CONTROL,
    LAYER_2_LOCAL_DETERMINISTIC,
    LAYER_3_LOCAL_SEMANTIC,
    LAYER_4_COMPLEX_REASONING
}

enum class ImmediateControlAction {
    STOP_ALL,
    EMERGENCY_STOP,
    PAUSE_MEDIA,
    RESUME_MEDIA,
    MUTE_AUDIO,
    UNMUTE_AUDIO
}

data class IntentStepSpec(
    val capabilityId: String,
    val arguments: JsonObject,
    val actionCategory: ActionCategory,
    val riskLevel: RiskLevel,
    val summary: String,
    val confidence: Float
)

sealed interface IntentRouteDecision {
    val layer: IntentLayer
    val normalizedUtterance: String
    val confidence: Float

    data class ImmediateControl(
        val action: ImmediateControlAction,
        override val normalizedUtterance: String,
        override val confidence: Float = 1.0f
    ) : IntentRouteDecision {
        override val layer: IntentLayer = IntentLayer.LAYER_1_IMMEDIATE_CONTROL
    }

    data class LocalActionPlan(
        override val layer: IntentLayer,
        val steps: List<IntentStepSpec>,
        override val normalizedUtterance: String,
        override val confidence: Float,
        val rationale: String
    ) : IntentRouteDecision

    data class ComplexReasoning(
        val prompt: String,
        val requiresMultimodal: Boolean = false,
        val requiresMultiStepPlanning: Boolean = false,
        val privacySensitive: Boolean = false,
        override val normalizedUtterance: String,
        override val confidence: Float = 0.5f
    ) : IntentRouteDecision {
        override val layer: IntentLayer = IntentLayer.LAYER_4_COMPLEX_REASONING
    }
}

/**
 * Central 4-layer IntentRouter (P3-1, MASTER_IMPLEMENTATION §9.1):
 * - Layer 1: Immediate safety/playback control (stop, cancel, emergency stop, pause/resume/mute)
 * - Layer 2: Local deterministic single or chained commands via [FastPathRouter] + schema check
 * - Layer 3: Local semantic understanding (polite/conversational commands, memory QA, entity extraction)
 * - Layer 4: Complex reasoning / research / multi-step planning / multimodal routed to [ModelRouter]
 */
@Singleton
class IntentRouter @Inject constructor(
    private val capabilityRegistry: CapabilityRegistry?
) {
    constructor() : this(capabilityRegistry = null)

    fun route(rawUtterance: String): IntentRouteDecision {
        val cleaned = cleanUtterance(rawUtterance)
        val lower = cleaned.lowercase()

        // Layer 1 — Immediate control
        matchLayer1Control(lower)?.let { action ->
            return IntentRouteDecision.ImmediateControl(
                action = action,
                normalizedUtterance = cleaned
            )
        }

        // Layer 2 — Local deterministic single or multi-step chained commands
        val clauses = splitIndependentClauses(cleaned)
        if (clauses.size > 1) {
            val matchedClauses = clauses.mapNotNull { clause ->
                FastPathRouter.route(clause)?.let { match ->
                    toStepSpec(match, confidence = 0.94f)
                }
            }
            if (matchedClauses.size == clauses.size && validateAllSteps(matchedClauses)) {
                return IntentRouteDecision.LocalActionPlan(
                    layer = IntentLayer.LAYER_2_LOCAL_DETERMINISTIC,
                    steps = matchedClauses,
                    normalizedUtterance = cleaned,
                    confidence = 0.94f,
                    rationale = "Deterministic ${matchedClauses.size}-step local chain"
                )
            }
        }

        // Layer 3 — Local semantic understanding (polite wrappers, natural phrasing, memory QA)
        matchLayer3Semantic(cleaned, lower)?.let { semanticPlan ->
            if (semanticPlan.confidence >= LAYER3_CONFIDENCE_THRESHOLD && validateAllSteps(semanticPlan.steps)) {
                return semanticPlan
            }
        }

        // Layer 2 — Single deterministic fast-path command
        FastPathRouter.route(cleaned)?.let { single ->
            val spec = toStepSpec(single, confidence = 0.97f)
            if (validateAllSteps(listOf(spec))) {
                return IntentRouteDecision.LocalActionPlan(
                    layer = IntentLayer.LAYER_2_LOCAL_DETERMINISTIC,
                    steps = listOf(spec),
                    normalizedUtterance = cleaned,
                    confidence = 0.97f,
                    rationale = "Deterministic fast path"
                )
            }
        }

        // Layer 4 — Advanced reasoning / complex goals / research / multimodal
        val needsMultimodal = Regex("\\b(image|photo|camera|picture|screenshot|pdf|document|ocr|scan|qr)\\b")
            .containsMatchIn(lower)
        val needsPlanning = clauses.size > 1 ||
            Regex("\\b(summarize|prepare|draft|email|compare|plan|research|and then|after that)\\b")
                .containsMatchIn(lower)
        val privacySensitive = Regex("\\b(password|private|secret|confidential|personal note)\\b")
            .containsMatchIn(lower)

        return IntentRouteDecision.ComplexReasoning(
            prompt = cleaned,
            requiresMultimodal = needsMultimodal,
            requiresMultiStepPlanning = needsPlanning,
            privacySensitive = privacySensitive,
            normalizedUtterance = cleaned,
            confidence = 0.45f
        )
    }

    private fun matchLayer1Control(lower: String): ImmediateControlAction? {
        if (lower.isEmpty()) return null
        return when {
            lower in setOf(
                "emergency stop",
                "stop everything",
                "abort everything",
                "halt all",
                "kill all tasks"
            ) -> ImmediateControlAction.EMERGENCY_STOP
            lower in setOf(
                "stop",
                "stop friday",
                "cancel",
                "cancel friday",
                "stop listening",
                "stop talking",
                "end conversation",
                "end the conversation",
                "stop conversation",
                "goodbye",
                "bye friday",
                "quiet",
                "be quiet",
                "shut up",
                "ruko",
                "band karo"
            ) -> ImmediateControlAction.STOP_ALL
            lower in setOf("mute", "mute audio", "mute sound") -> ImmediateControlAction.MUTE_AUDIO
            lower in setOf("unmute", "unmute audio", "unmute sound") -> ImmediateControlAction.UNMUTE_AUDIO
            lower in setOf("pause", "pause music", "pause playback", "pause media", "pause song") ->
                ImmediateControlAction.PAUSE_MEDIA
            lower in setOf("resume", "resume music", "resume playback", "play music") ->
                ImmediateControlAction.RESUME_MEDIA
            else -> null
        }
    }

    private fun matchLayer3Semantic(cleaned: String, lower: String): IntentRouteDecision.LocalActionPlan? {
        // Polite wrapper stripping: "Could you please turn on the flashlight for me?"
        val strippedPolite = cleaned
            .replace(
                Regex(
                    "^(?:hey\\s+)?(?:can|could|would|will)\\s+you\\s+(?:please\\s+)?",
                    RegexOption.IGNORE_CASE
                ),
                ""
            )
            .replace(Regex("^(?:please\\s+|kindly\\s+|i\\s+want\\s+you\\s+to\\s+|i\\s+need\\s+you\\s+to\\s+)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(?:for\\s+me|please|right\\s+now|now)$", RegexOption.IGNORE_CASE), "")
            .trim()
        if (strippedPolite != cleaned && strippedPolite.isNotBlank()) {
            FastPathRouter.route(strippedPolite)?.let { match ->
                return IntentRouteDecision.LocalActionPlan(
                    layer = IntentLayer.LAYER_3_LOCAL_SEMANTIC,
                    steps = listOf(toStepSpec(match, confidence = 0.86f)),
                    normalizedUtterance = cleaned,
                    confidence = 0.86f,
                    rationale = "Normalized polite phrasing -> ${match.toolName}"
                )
            }
        }

        // Natural memory recall phrasing: "what did I tell you about ...", "do you know my ..."
        val memoryQueryMatch = Regex(
            "^(?:what\\s+did\\s+i\\s+(?:tell|say\\s+to)\\s+you\\s+about|do\\s+you\\s+(?:remember|know)\\s+(?:my|about|what)?|tell\\s+me\\s+what\\s+you\\s+know\\s+about)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (memoryQueryMatch != null) {
            val query = memoryQueryMatch.groupValues[1].trim()
            if (query.isNotBlank()) {
                val spec = IntentStepSpec(
                    capabilityId = "recall_memory",
                    arguments = buildJsonObject { put("query", query) },
                    actionCategory = ActionCategory.READ_INFO,
                    riskLevel = RiskLevel.READ,
                    summary = "Recall memory: $query",
                    confidence = 0.84f
                )
                return IntentRouteDecision.LocalActionPlan(
                    layer = IntentLayer.LAYER_3_LOCAL_SEMANTIC,
                    steps = listOf(spec),
                    normalizedUtterance = cleaned,
                    confidence = 0.84f,
                    rationale = "Local semantic memory lookup"
                )
            }
        }

        // Natural memory storage phrasing: "note that ...", "keep in mind that ...", "save that ..."
        val noteMatch = Regex(
            "^(?:(?:make\\s+a\\s+note|note|keep\\s+in\\s+mind)\\s+(?:that\\s+)?(.+)|my\\s+preferred\\s+(.+?)\\s+is\\s+(.+))$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (noteMatch != null) {
            val fact = if (noteMatch.groupValues[3].isNotBlank()) {
                "preferred ${noteMatch.groupValues[2].trim()} is ${noteMatch.groupValues[3].trim()}"
            } else {
                cleaned.replace(Regex("^(?:make\\s+a\\s+note|note|keep\\s+in\\s+mind)\\s+(?:that\\s+)?", RegexOption.IGNORE_CASE), "").trim()
            }
            if (fact.isNotBlank()) {
                val spec = IntentStepSpec(
                    capabilityId = "remember_fact",
                    arguments = buildJsonObject {
                        put("content", fact)
                        put("category", if (lower.contains("prefer")) "preference" else "fact")
                        put("source", "voice")
                    },
                    actionCategory = ActionCategory.DEVICE_CONTROL,
                    riskLevel = RiskLevel.LOW,
                    summary = "Remember: ${fact.take(40)}",
                    confidence = 0.82f
                )
                return IntentRouteDecision.LocalActionPlan(
                    layer = IntentLayer.LAYER_3_LOCAL_SEMANTIC,
                    steps = listOf(spec),
                    normalizedUtterance = cleaned,
                    confidence = 0.82f,
                    rationale = "Local semantic memory write"
                )
            }
        }

        // Natural battery / storage / diagnostics queries
        if (Regex("\\b(battery\\s+percentage|how\\s+much\\s+battery|battery\\s+level)\\b").containsMatchIn(lower)) {
            return IntentRouteDecision.LocalActionPlan(
                layer = IntentLayer.LAYER_3_LOCAL_SEMANTIC,
                steps = listOf(
                    IntentStepSpec(
                        capabilityId = "plugin_device_status",
                        arguments = buildJsonObject {},
                        actionCategory = ActionCategory.PLUGIN_TOOL,
                        riskLevel = RiskLevel.READ,
                        summary = "Check battery & device status",
                        confidence = 0.88f
                    )
                ),
                normalizedUtterance = cleaned,
                confidence = 0.88f,
                rationale = "Local semantic battery query"
            )
        }

        if (Regex("\\b(free\\s+storage|how\\s+much\\s+(?:ram|memory|storage)|device\\s+temperature|thermal\\s+status)\\b")
                .containsMatchIn(lower)
        ) {
            return IntentRouteDecision.LocalActionPlan(
                layer = IntentLayer.LAYER_3_LOCAL_SEMANTIC,
                steps = listOf(
                    IntentStepSpec(
                        capabilityId = "device_diagnostics",
                        arguments = buildJsonObject {},
                        actionCategory = ActionCategory.READ_INFO,
                        riskLevel = RiskLevel.READ,
                        summary = "Inspect device diagnostics",
                        confidence = 0.85f
                    )
                ),
                normalizedUtterance = cleaned,
                confidence = 0.85f,
                rationale = "Local semantic diagnostics query"
            )
        }

        if (Regex("\\b(am\\s+i\\s+free|any\\s+calendar\\s+conflicts|check\\s+schedule\\s+conflicts)\\b")
                .containsMatchIn(lower)
        ) {
            return IntentRouteDecision.LocalActionPlan(
                layer = IntentLayer.LAYER_3_LOCAL_SEMANTIC,
                steps = listOf(
                    IntentStepSpec(
                        capabilityId = "manage_calendar",
                        arguments = buildJsonObject { put("action", "check_conflicts") },
                        actionCategory = ActionCategory.READ_INFO,
                        riskLevel = RiskLevel.READ,
                        summary = "Check calendar conflicts",
                        confidence = 0.84f
                    )
                ),
                normalizedUtterance = cleaned,
                confidence = 0.84f,
                rationale = "Local semantic calendar conflict check"
            )
        }

        // Zero-network multilingual semantic classifier (English, Hinglish, Gujarati-English cues)
        val semantic = LocalSemanticRouter.classify(cleaned, minConfidence = LAYER3_CONFIDENCE_THRESHOLD)
        when (semantic.domain) {
            LocalIntentDomain.DEVICE_STATUS -> return IntentRouteDecision.LocalActionPlan(
                layer = IntentLayer.LAYER_3_LOCAL_SEMANTIC,
                steps = listOf(
                    IntentStepSpec(
                        capabilityId = "plugin_device_status",
                        arguments = buildJsonObject {},
                        actionCategory = ActionCategory.PLUGIN_TOOL,
                        riskLevel = RiskLevel.READ,
                        summary = "Check device status (${semantic.matchedTerms.firstOrNull().orEmpty()})",
                        confidence = semantic.confidence
                    )
                ),
                normalizedUtterance = cleaned,
                confidence = semantic.confidence,
                rationale = "LocalSemanticRouter -> DEVICE_STATUS"
            )
            LocalIntentDomain.CALENDAR_CONFLICT -> return IntentRouteDecision.LocalActionPlan(
                layer = IntentLayer.LAYER_3_LOCAL_SEMANTIC,
                steps = listOf(
                    IntentStepSpec(
                        capabilityId = "manage_calendar",
                        arguments = buildJsonObject { put("action", "check_conflicts") },
                        actionCategory = ActionCategory.READ_INFO,
                        riskLevel = RiskLevel.READ,
                        summary = "Check calendar conflicts",
                        confidence = semantic.confidence
                    )
                ),
                normalizedUtterance = cleaned,
                confidence = semantic.confidence,
                rationale = "LocalSemanticRouter -> CALENDAR_CONFLICT"
            )
            LocalIntentDomain.MEMORY_RECALL -> {
                val query = semantic.extractedEntity?.takeIf { it.isNotBlank() } ?: cleaned
                return IntentRouteDecision.LocalActionPlan(
                    layer = IntentLayer.LAYER_3_LOCAL_SEMANTIC,
                    steps = listOf(
                        IntentStepSpec(
                            capabilityId = "recall_memory",
                            arguments = buildJsonObject { put("query", query) },
                            actionCategory = ActionCategory.READ_INFO,
                            riskLevel = RiskLevel.READ,
                            summary = "Recall memory: ${query.take(40)}",
                            confidence = semantic.confidence
                        )
                    ),
                    normalizedUtterance = cleaned,
                    confidence = semantic.confidence,
                    rationale = "LocalSemanticRouter -> MEMORY_RECALL"
                )
            }
            else -> Unit
        }

        return null
    }

    private fun validateAllSteps(steps: List<IntentStepSpec>): Boolean {
        val reg = capabilityRegistry ?: return true
        return steps.all { step ->
            val cap = reg.findCapability(step.capabilityId) ?: return@all false
            val argsOk = reg.validateArguments(step.capabilityId, step.arguments).valid
            cap.capabilityId == step.capabilityId && argsOk
        }
    }

    private fun toStepSpec(match: FastPathMatch, confidence: Float): IntentStepSpec =
        IntentStepSpec(
            capabilityId = match.toolName,
            arguments = match.args,
            actionCategory = match.actionCategory,
            riskLevel = match.riskLevel,
            summary = match.displaySummary,
            confidence = confidence
        )

    private fun cleanUtterance(raw: String): String =
        FastPathRouter.stripLeadingWakePrefix(raw)

    private fun splitIndependentClauses(cleaned: String): List<String> {
        val parts = cleaned.split(Regex("\\s+(?:and\\s+then|then|and)\\s+", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        // Keep SMS/message bodies intact when "and" appears inside the message text
        if (parts.size > 1 && Regex("\\b(?:saying|that|:)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleaned)) {
            return listOf(cleaned)
        }
        return if (parts.size in 2..4) parts else listOf(cleaned)
    }

    companion object {
        const val LAYER3_CONFIDENCE_THRESHOLD = 0.72f
    }
}
