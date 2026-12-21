package com.friday.assistant.voice

import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.orchestration.AgentTask
import com.friday.assistant.core.orchestration.TaskConstraints
import com.friday.assistant.core.safety.AuthorizationEngine
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.providers.ModelRoute
import com.friday.assistant.providers.ModelRouter
import com.friday.assistant.providers.RouteSelectionDecision
import com.friday.assistant.providers.RouteSelectionRequest
import com.friday.assistant.settings.FridaySettings
import com.friday.assistant.tools.CapabilityRegistry
import com.friday.assistant.tools.ObservationEngine
import com.friday.assistant.tools.ResultVerifier
import com.friday.assistant.tools.ToolRegistry
import com.friday.assistant.tools.router.IntentRouteDecision
import com.friday.assistant.tools.router.IntentRouter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single centralized intelligence orchestrator (P3-4, §7 & §9):
 * Understand (IntentRouter) → Plan (TaskPlanner) → Validate (CapabilityRegistry) →
 * Authorize (AuthorizationEngine) → Observe → Execute (TaskExecutor) → Observe → Verify (ResultVerifier) →
 * Recover / Revise (RecoveryCoordinator).
 */
@Singleton
class ConversationOrchestrator @Inject constructor(
    val intentRouter: IntentRouter,
    val capabilityRegistry: CapabilityRegistry,
    val taskPlanner: TaskPlanner,
    val taskExecutor: TaskExecutor,
    val recoveryCoordinator: RecoveryCoordinator,
    val authorizationEngine: AuthorizationEngine,
    val modelRouter: ModelRouter,
    val auditLogger: AuditLogger
) {
    val activeTask: StateFlow<AgentTask?> = taskExecutor.activeTask

    private val _lastRouteDecision = MutableStateFlow<IntentRouteDecision?>(null)
    val lastRouteDecision: StateFlow<IntentRouteDecision?> = _lastRouteDecision.asStateFlow()

    private val _lastModelSelection = MutableStateFlow<RouteSelectionDecision?>(null)
    val lastModelSelection: StateFlow<RouteSelectionDecision?> = _lastModelSelection.asStateFlow()

    fun classifyIntent(utterance: String): IntentRouteDecision =
        intentRouter.route(utterance).also { _lastRouteDecision.value = it }

    suspend fun selectCloudOrLocalRoute(
        decision: IntentRouteDecision.ComplexReasoning,
        settings: FridaySettings
    ): RouteSelectionDecision {
        val route = when {
            decision.requiresMultimodal -> ModelRoute.VISION
            decision.requiresMultiStepPlanning -> ModelRoute.COMPLEX_REASONING
            else -> ModelRoute.GENERAL_CONVERSATION
        }
        val selected = modelRouter.selectRoute(
            request = RouteSelectionRequest(
                route = route,
                languageBcp47 = settings.language.bcp47,
                privacySensitive = decision.privacySensitive || settings.privateMode,
                requiresToolCalling = true,
                requiresVision = decision.requiresMultimodal
            ),
            settings = settings
        )
        _lastModelSelection.value = selected
        return selected
    }

    suspend fun executeLocalIntent(
        decision: IntentRouteDecision.LocalActionPlan,
        settings: FridaySettings,
        gateway: StepAuthorizationGateway,
        onTaskUpdated: (AgentTask) -> Unit = {}
    ): TaskExecutionReport {
        val task = taskPlanner.planFromLocalIntent(
            decision = decision,
            constraints = TaskConstraints(
                privacySensitive = settings.privateMode,
                offlineOnly = settings.privateMode
            ),
            sequentialChain = decision.steps.size > 1 && decision.normalizedUtterance.contains("then", ignoreCase = true)
        )
        return taskExecutor.executeTask(
            initialTask = task,
            confirmationRules = settings.confirmationRules,
            gateway = gateway,
            onTaskUpdated = onTaskUpdated
        )
    }

    suspend fun executeCloudToolCall(
        callId: String,
        toolName: String,
        arguments: JsonObject,
        settings: FridaySettings,
        gateway: StepAuthorizationGateway
    ): TaskExecutionReport {
        val task = taskPlanner.planFromToolCalls(
            goal = "Cloud tool: $toolName",
            calls = listOf(
                PlannedToolCall(
                    callId = callId,
                    capabilityId = toolName,
                    arguments = arguments
                )
            ),
            constraints = TaskConstraints(privacySensitive = settings.privateMode)
        )
        return taskExecutor.executeTask(
            initialTask = task,
            confirmationRules = settings.confirmationRules,
            gateway = gateway
        )
    }

    fun tryRevisePendingRecipient(newRecipient: String): LiveRevisionOutcome? {
        val current = activeTask.value ?: return null
        if (current.status.isTerminal) return null
        return recoveryCoordinator.applyLiveRevision(
            task = current,
            revisedGoal = "${current.goal} (revised recipient: $newRecipient)"
        ) { step ->
            if (step.capability in setOf("send_sms", "social_message", "place_call", "reply_notification")) {
                val updatedArgs = buildJsonObject {
                    step.arguments.forEach { (k, v) ->
                        if (k !in setOf("recipient_query", "contact_query", "phone_number")) {
                            put(k, v)
                        }
                    }
                    val digitsOnly = newRecipient.replace(Regex("[\\s\\-()]"), "")
                    if (Regex("^\\+?\\d{4,15}$").matches(digitsOnly)) {
                        put("phone_number", digitsOnly)
                    } else {
                        put("recipient_query", newRecipient)
                        if (step.capability == "place_call") put("contact_query", newRecipient)
                    }
                }
                step.copy(arguments = updatedArgs)
            } else {
                step
            }
        }
    }

    fun clearPrivateContext() {
        taskExecutor.clearPrivateContext()
        _lastRouteDecision.value = null
        _lastModelSelection.value = null
    }

    suspend fun emergencyStopAll(reason: String = "Emergency stop"): AgentTask? {
        val stopped = recoveryCoordinator.emergencyStop(activeTask.value)
        auditLogger.log(
            AuditEvent(
                category = "SAFETY",
                action = "EMERGENCY_STOP",
                summary = "$reason (active authorizations invalidated)",
                riskLevel = RiskLevel.HIGH,
                outcome = "STOPPED"
            )
        )
        return stopped
    }

    companion object {
        /**
         * Convenience factory for secondary-constructor tests that construct [VoiceConversationController] directly.
         */
        fun createDefaultForLegacyWiring(
            toolRegistry: ToolRegistry,
            modelRouter: ModelRouter,
            auditLogger: AuditLogger
        ): ConversationOrchestrator {
            val capabilityRegistry = CapabilityRegistry(toolRegistry)
            val intentRouter = IntentRouter(capabilityRegistry)
            val authorizationEngine = AuthorizationEngine()
            val observationEngine = ObservationEngine()
            val resultVerifier = ResultVerifier()
            val taskPlanner = TaskPlanner(capabilityRegistry)
            val recoveryCoordinator = RecoveryCoordinator(
                authorizationEngine = authorizationEngine,
                capabilityRegistry = capabilityRegistry,
                resultVerifier = resultVerifier
            )
            val taskExecutor = TaskExecutor(
                capabilityRegistry = capabilityRegistry,
                authorizationEngine = authorizationEngine,
                observationEngine = observationEngine,
                resultVerifier = resultVerifier,
                recoveryCoordinator = recoveryCoordinator,
                taskPlanner = taskPlanner,
                auditLogger = auditLogger
            )
            return ConversationOrchestrator(
                intentRouter = intentRouter,
                capabilityRegistry = capabilityRegistry,
                taskPlanner = taskPlanner,
                taskExecutor = taskExecutor,
                recoveryCoordinator = recoveryCoordinator,
                authorizationEngine = authorizationEngine,
                modelRouter = modelRouter,
                auditLogger = auditLogger
            )
        }
    }
}
