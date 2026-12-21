package com.friday.assistant.voice

import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.orchestration.AgentTask
import com.friday.assistant.core.orchestration.OutcomeStage
import com.friday.assistant.core.orchestration.ResourceLock
import com.friday.assistant.core.orchestration.StepStatus
import com.friday.assistant.core.orchestration.TaskStatus
import com.friday.assistant.core.orchestration.TaskStep
import com.friday.assistant.core.orchestration.VerificationEvidence
import com.friday.assistant.core.safety.AuthorizationBinding
import com.friday.assistant.core.safety.AuthorizationDecision
import com.friday.assistant.core.safety.AuthorizationEngine
import com.friday.assistant.core.safety.ConfirmationPolicy
import com.friday.assistant.core.safety.ConfirmationSource
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.settings.ConfirmationRules
import com.friday.assistant.tools.CapabilityAvailability
import com.friday.assistant.tools.CapabilityRegistry
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ObservationEngine
import com.friday.assistant.tools.ResultVerifier
import com.friday.assistant.tools.ToolCandidate
import com.friday.assistant.tools.ToolExecutionResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class TaskExecutionReport(
    val task: AgentTask,
    val stepOutputs: Map<String, ToolExecutionResult>,
    val overallSuccess: Boolean,
    val spokenSummary: String
)

interface StepAuthorizationGateway {
    suspend fun chooseCandidate(
        task: AgentTask,
        step: TaskStep,
        tool: FridayTool,
        summary: String?,
        readBackPrompt: String?,
        candidates: List<ToolCandidate>
    ): ToolCandidate?

    suspend fun requestConfirmation(
        task: AgentTask,
        step: TaskStep,
        tool: FridayTool,
        binding: AuthorizationBinding,
        readBackPrompt: String
    ): Pair<ConfirmationSource, String?>?
}

/**
 * Executes typed [AgentTask] DAGs through the closed-loop pipeline (P3-3, P3-4, §9.3):
 * Validate → Prepare → Authorize (action-bound) → Observe → Execute → Observe → Verify → Recover/Complete.
 */
@Singleton
class TaskExecutor @Inject constructor(
    private val capabilityRegistry: CapabilityRegistry,
    private val authorizationEngine: AuthorizationEngine,
    private val observationEngine: ObservationEngine,
    private val resultVerifier: ResultVerifier,
    private val recoveryCoordinator: RecoveryCoordinator,
    private val taskPlanner: TaskPlanner,
    private val auditLogger: AuditLogger
) {
    private val lockMutexes = ConcurrentHashMap<ResourceLock, Mutex>()
    private val _activeTask = MutableStateFlow<AgentTask?>(null)
    val activeTask: StateFlow<AgentTask?> = _activeTask.asStateFlow()
    private var privacyEpoch = 0L

    @Synchronized
    fun clearPrivateContext() {
        privacyEpoch++
        _activeTask.value = null
    }

    @Synchronized
    private fun publishTask(task: AgentTask, epoch: Long, callback: (AgentTask) -> Unit) {
        if (epoch != privacyEpoch) throw kotlinx.coroutines.CancellationException("Privacy context cleared")
        _activeTask.value = task
        callback(task)
    }

    suspend fun executeTask(
        initialTask: AgentTask,
        confirmationRules: ConfirmationRules,
        gateway: StepAuthorizationGateway,
        onTaskUpdated: (AgentTask) -> Unit = {}
    ): TaskExecutionReport {
        val executionEpoch = synchronized(this) { privacyEpoch }
        var currentTask = initialTask.copy(status = TaskStatus.VALIDATED, updatedAt = System.currentTimeMillis())
        publishTask(currentTask, executionEpoch, onTaskUpdated)

        val stepOutputs = ConcurrentHashMap<String, ToolExecutionResult>()
        val identicalFailureCounts = ConcurrentHashMap<String, Int>()
        val lastFailureByStep = ConcurrentHashMap<String, String>()
        val startedAtMs = System.currentTimeMillis()

        authorizationEngine.resetEmergencyStop()
        currentTask = currentTask.copy(status = TaskStatus.RUNNING, updatedAt = System.currentTimeMillis())
        publishTask(currentTask, executionEpoch, onTaskUpdated)

        while (!currentTask.status.isTerminal) {
            if (System.currentTimeMillis() - startedAtMs > currentTask.constraints.deadlineMs) {
                currentTask = currentTask.copy(
                    status = TaskStatus.FAILED,
                    updatedAt = System.currentTimeMillis(),
                    steps = currentTask.steps.map { s ->
                        if (s.status.isTerminal) s else s.copy(
                            status = StepStatus.FAILED,
                            lastError = "Task deadline (${currentTask.constraints.deadlineMs} ms) exceeded"
                        )
                    }
                )
                break
            }

            val executableWave = taskPlanner.findExecutableWave(currentTask)
            if (executableWave.isEmpty()) {
                val allCompleted = currentTask.steps.all {
                    it.status == StepStatus.COMPLETED || it.status == StepStatus.SKIPPED
                }
                val anyCancelled = currentTask.steps.any { it.status == StepStatus.CANCELLED }
                currentTask = currentTask.copy(
                    status = when {
                        allCompleted -> TaskStatus.COMPLETED
                        anyCancelled -> TaskStatus.CANCELLED
                        else -> TaskStatus.FAILED
                    },
                    updatedAt = System.currentTimeMillis()
                )
                break
            }

            val batch = if (currentTask.constraints.allowConcurrentSafeSteps) {
                executableWave
            } else {
                listOf(executableWave.first())
            }

            val updatedBatch = coroutineScope {
                batch.map { step ->
                    async {
                        executeSingleStepWithLocks(
                            taskSnapshot = currentTask,
                            step = step,
                            confirmationRules = confirmationRules,
                            gateway = gateway,
                            stepOutputs = stepOutputs,
                            identicalFailureCounts = identicalFailureCounts,
                            lastFailureByStep = lastFailureByStep
                        )
                    }
                }.awaitAll()
            }

            val updatesById = updatedBatch.associateBy { it.id }
            val nextSteps = currentTask.steps.map { updatesById[it.id] ?: it }
            val nextStatus = when {
                nextSteps.any { it.status == StepStatus.CANCELLED } -> TaskStatus.CANCELLED
                nextSteps.any { it.status == StepStatus.FAILED || it.status == StepStatus.AMBIGUOUS } -> TaskStatus.FAILED
                nextSteps.all { it.status == StepStatus.COMPLETED || it.status == StepStatus.SKIPPED } -> TaskStatus.COMPLETED
                else -> TaskStatus.RUNNING
            }
            currentTask = currentTask.copy(
                steps = nextSteps,
                status = nextStatus,
                updatedAt = System.currentTimeMillis()
            )
            publishTask(currentTask, executionEpoch, onTaskUpdated)
        }

        publishTask(currentTask, executionEpoch, onTaskUpdated)

        val spokenSummary = buildTaskSpokenSummary(currentTask, stepOutputs)
        return TaskExecutionReport(
            task = currentTask,
            stepOutputs = stepOutputs.toMap(),
            overallSuccess = currentTask.status == TaskStatus.COMPLETED,
            spokenSummary = spokenSummary
        )
    }

    private suspend fun executeSingleStepWithLocks(
        taskSnapshot: AgentTask,
        step: TaskStep,
        confirmationRules: ConfirmationRules,
        gateway: StepAuthorizationGateway,
        stepOutputs: ConcurrentHashMap<String, ToolExecutionResult>,
        identicalFailureCounts: ConcurrentHashMap<String, Int>,
        lastFailureByStep: ConcurrentHashMap<String, String>
    ): TaskStep {
        val sortedLocks = step.resourceLocks.sortedBy { it.ordinal }
        return acquireLocksAndRun(sortedLocks, 0) {
            executeSingleStepLoop(
                taskSnapshot = taskSnapshot,
                initialStep = step,
                confirmationRules = confirmationRules,
                gateway = gateway,
                stepOutputs = stepOutputs,
                identicalFailureCounts = identicalFailureCounts,
                lastFailureByStep = lastFailureByStep
            )
        }
    }

    private suspend fun acquireLocksAndRun(
        locks: List<ResourceLock>,
        index: Int,
        block: suspend () -> TaskStep
    ): TaskStep {
        if (index >= locks.size) return block()
        val mutex = lockMutexes.getOrPut(locks[index]) { Mutex() }
        return mutex.withLock {
            acquireLocksAndRun(locks, index + 1, block)
        }
    }

    private suspend fun executeSingleStepLoop(
        taskSnapshot: AgentTask,
        initialStep: TaskStep,
        confirmationRules: ConfirmationRules,
        gateway: StepAuthorizationGateway,
        stepOutputs: ConcurrentHashMap<String, ToolExecutionResult>,
        identicalFailureCounts: ConcurrentHashMap<String, Int>,
        lastFailureByStep: ConcurrentHashMap<String, String>
    ): TaskStep {
        var step = initialStep
        while (true) {
            val meta = capabilityRegistry.findCapability(step.capability, confirmationRules)
            val tool = capabilityRegistry.findTool(step.capability)
            if (meta == null || tool == null) {
                val cat = resultVerifier.inferFailureCategory("Tool '${step.capability}' is not registered")
                return step.copy(
                    status = StepStatus.FAILED,
                    lastError = "Capability '${step.capability}' unavailable",
                    lastFailureCategory = cat
                )
            }

            if (meta.availability == CapabilityAvailability.MISSING_PERMISSION && !tool.allowsDegradedPermissionExecution) {
                val msg = "Missing permission(s): ${meta.missingPermissions.joinToString()}"
                return step.copy(
                    status = StepStatus.FAILED,
                    lastError = msg,
                    lastFailureCategory = resultVerifier.inferFailureCategory("permission $msg")
                )
            }
            if (meta.availability == CapabilityAvailability.MISSING_APP) {
                val msg = "Required app not installed: ${meta.requiredApplication.joinToString()}"
                return step.copy(
                    status = StepStatus.FAILED,
                    lastError = msg,
                    lastFailureCategory = resultVerifier.inferFailureCategory("not installed $msg")
                )
            }

            val validation = capabilityRegistry.validateArguments(step.capability, step.arguments)
            if (!validation.valid) {
                val msg = validation.errors.joinToString("; ")
                return step.copy(
                    status = StepStatus.FAILED,
                    lastError = msg,
                    lastFailureCategory = resultVerifier.inferFailureCategory("invalid argument $msg")
                )
            }

            // Prepare & disambiguate
            var workingArgs = step.arguments
            var prep = tool.prepare(workingArgs)
            if (!prep.readyToConfirmOrExecute && prep.candidates.isNotEmpty()) {
                val chosen = gateway.chooseCandidate(
                    task = taskSnapshot,
                    step = step,
                    tool = tool,
                    summary = prep.confirmationSummary,
                    readBackPrompt = prep.readBackPrompt,
                    candidates = prep.candidates
                ) ?: return step.copy(
                    status = StepStatus.CANCELLED,
                    lastError = "Cancelled during candidate selection"
                )
                workingArgs = chosen.patchedArgs
                prep = tool.prepare(workingArgs)
            }

            if (!prep.readyToConfirmOrExecute) {
                val msg = prep.failureMessage ?: "Unable to prepare ${tool.name}"
                return step.copy(
                    status = StepStatus.FAILED,
                    lastError = msg,
                    lastFailureCategory = resultVerifier.inferFailureCategory(msg)
                )
            }

            // Action-bound Authorization gate
            val needsConfirmation = prep.forceConfirmation || ConfirmationPolicy.requiresConfirmation(
                category = tool.actionCategory,
                riskLevel = tool.riskLevel,
                confirmCalls = confirmationRules.confirmCalls,
                confirmMessages = confirmationRules.confirmMessages,
                confirmPosts = confirmationRules.confirmPosts,
                confirmDeletes = confirmationRules.confirmDeletes
            )
            if (needsConfirmation) {
                val summary = prep.confirmationSummary ?: tool.description
                val readBackPrompt = prep.readBackPrompt ?: "Confirm: $summary. Say yes or tap Confirm."
                val requiresBio = confirmationRules.requireBiometricForSensitiveActions &&
                    tool.riskLevel == RiskLevel.HIGH
                val binding = authorizationEngine.createBinding(
                    taskId = taskSnapshot.id,
                    taskRevision = taskSnapshot.revision,
                    stepId = step.id,
                    capabilityId = tool.name,
                    actionCategory = tool.actionCategory,
                    riskLevel = tool.riskLevel,
                    args = prep.resolvedArgs,
                    summary = summary,
                    requiresBiometric = requiresBio
                )
                val confirmationReply = gateway.requestConfirmation(
                    task = taskSnapshot,
                    step = step,
                    tool = tool,
                    binding = binding,
                    readBackPrompt = readBackPrompt
                )
                if (confirmationReply == null) {
                    auditLogger.log(
                        AuditEvent(
                            category = "CONFIRMATION",
                            action = tool.name,
                            summary = "$summary — cancelled or timed out",
                            riskLevel = tool.riskLevel,
                            outcome = "REJECTED"
                        )
                    )
                    return step.copy(
                        status = StepStatus.CANCELLED,
                        lastError = "Cancelled by user"
                    )
                }
                val (source, spokenPhrase) = confirmationReply
                val authDecision = authorizationEngine.authorize(
                    binding = binding,
                    source = source,
                    readBackCompleted = true,
                    isAssistantSpeaking = false,
                    spokenPhrase = spokenPhrase
                )
                if (authDecision !is AuthorizationDecision.Approved) {
                    val reason = (authDecision as AuthorizationDecision.Rejected).reason
                    auditLogger.log(
                        AuditEvent(
                            category = "CONFIRMATION",
                            action = tool.name,
                            summary = "$summary — rejected: $reason",
                            riskLevel = tool.riskLevel,
                            outcome = "REJECTED"
                        )
                    )
                    return step.copy(
                        status = StepStatus.CANCELLED,
                        lastError = reason
                    )
                }
                auditLogger.log(
                    AuditEvent(
                        category = "CONFIRMATION",
                        action = tool.name,
                        summary = "$summary — approved (${source.name})",
                        riskLevel = tool.riskLevel,
                        outcome = "APPROVED"
                    )
                )
                val preExecCheck = authorizationEngine.validateBeforeExecute(binding, authDecision.token)
                if (preExecCheck !is AuthorizationDecision.Approved) {
                    val reason = (preExecCheck as AuthorizationDecision.Rejected).reason
                    return step.copy(
                        status = StepStatus.CANCELLED,
                        lastError = reason
                    )
                }
            }

            // Observe (Pre) -> Execute -> Observe (Post) -> Verify
            val preObs = observationEngine.observeNow()
            val execResult = withTimeoutOrNull(step.timeoutMs) {
                tool.execute(prep.resolvedArgs)
            } ?: ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"Step timed out"}""",
                spokenSummary = "${tool.name} timed out."
            )
            val postObs = observationEngine.observeNow()
            val evidence = resultVerifier.verifyStep(
                step = step.copy(arguments = prep.resolvedArgs),
                tool = tool,
                preObservation = preObs,
                executionResult = execResult,
                postObservation = postObs
            )
            stepOutputs[step.id] = execResult

            auditLogger.log(
                AuditEvent(
                    category = "ORCHESTRATOR",
                    action = tool.name,
                    summary = "${execResult.spokenSummary} [stage=${evidence.stage}, verified=${evidence.verified}]",
                    riskLevel = tool.riskLevel,
                    outcome = evidence.stage.name
                )
            )

            if (evidence.verified && execResult.success) {
                return step.copy(
                    arguments = prep.resolvedArgs,
                    status = StepStatus.COMPLETED,
                    verificationEvidence = evidence,
                    lastError = null,
                    lastFailureCategory = null
                )
            }

            val errText = evidence.detail.ifBlank { execResult.spokenSummary }
            val prevErr = lastFailureByStep[step.id]
            val sameCount = if (prevErr == errText) {
                (identicalFailureCounts[step.id] ?: 1) + 1
            } else {
                1
            }
            lastFailureByStep[step.id] = errText
            identicalFailureCounts[step.id] = sameCount

            val evaluatedStep = step.copy(
                arguments = prep.resolvedArgs,
                lastError = errText,
                verificationEvidence = evidence,
                lastFailureCategory = resultVerifier.inferFailureCategory(errText, evidence)
            )

            when (
                val recovery = recoveryCoordinator.decideStepRecovery(
                    task = taskSnapshot,
                    step = evaluatedStep,
                    errorMessage = errText,
                    repeatedFailureCountForStep = sameCount
                )
            ) {
                is RecoveryAction.RetryStep -> {
                    delay(recovery.delayMs)
                    step = evaluatedStep.copy(retryCount = evaluatedStep.retryCount + 1)
                    continue
                }
                is RecoveryAction.FallbackCapability -> {
                    step = evaluatedStep.copy(
                        capability = recovery.fallbackCapabilityId,
                        retryCount = evaluatedStep.retryCount + 1
                    )
                    continue
                }
                is RecoveryAction.ReconcileFirst -> {
                    val reconcileVerify = runCatching { tool.verify(execResult) }.getOrNull()
                    if (reconcileVerify?.verified == true) {
                        val reconciledEvidence = VerificationEvidence(
                            verified = true,
                            stage = OutcomeStage.SUBMITTED,
                            detail = "${reconcileVerify.detail} (reconciled)",
                            observableSource = "reconciliation",
                            needsReconciliation = false
                        )
                        return evaluatedStep.copy(
                            status = StepStatus.COMPLETED,
                            verificationEvidence = reconciledEvidence,
                            lastError = null
                        )
                    }
                    return evaluatedStep.copy(
                        status = StepStatus.AMBIGUOUS,
                        lastError = recovery.reason
                    )
                }
                is RecoveryAction.AskUser -> {
                    return evaluatedStep.copy(
                        status = StepStatus.FAILED,
                        lastError = recovery.prompt,
                        lastFailureCategory = recovery.category
                    )
                }
                is RecoveryAction.Abort -> {
                    return evaluatedStep.copy(
                        status = StepStatus.FAILED,
                        lastError = recovery.reason,
                        lastFailureCategory = recovery.category
                    )
                }
            }
        }
    }

    private fun buildTaskSpokenSummary(
        task: AgentTask,
        outputs: Map<String, ToolExecutionResult>
    ): String {
        val summaries = task.steps.mapNotNull { step ->
            val out = outputs[step.id]
            when (step.status) {
                StepStatus.COMPLETED -> out?.spokenSummary ?: "${step.capability} completed."
                StepStatus.AMBIGUOUS -> step.lastError ?: "${step.capability} outcome is uncertain."
                StepStatus.CANCELLED -> "Cancelled ${step.capability}."
                StepStatus.FAILED -> step.lastError ?: "${step.capability} failed."
                else -> null
            }
        }
        return if (summaries.isNotEmpty()) {
            summaries.joinToString(" ")
        } else {
            "Task ${task.status.name.lowercase()}."
        }
    }
}
