package com.friday.assistant.voice

import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.orchestration.AgentTask
import com.friday.assistant.core.orchestration.FailureCategory
import com.friday.assistant.core.orchestration.ResourceLock
import com.friday.assistant.core.orchestration.StepStatus
import com.friday.assistant.core.orchestration.TaskConstraints
import com.friday.assistant.core.orchestration.TaskStatus
import com.friday.assistant.core.orchestration.TaskStep
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.AuthorizationBinding
import com.friday.assistant.core.safety.AuthorizationDecision
import com.friday.assistant.core.safety.AuthorizationEngine
import com.friday.assistant.core.safety.ConfirmationSource
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.settings.ConfirmationRules
import com.friday.assistant.tools.CapabilityRegistry
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ObservationEngine
import com.friday.assistant.tools.ResultVerifier
import com.friday.assistant.tools.ToolCandidate
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolPreparationResult
import com.friday.assistant.tools.ToolRegistry
import com.friday.assistant.tools.ToolVerificationResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TaskOrchestratorUnitTest {

    private class FakeAuditLogger : AuditLogger {
        private val flow = MutableStateFlow<List<AuditEvent>>(emptyList())
        override fun observeRecent(limit: Int): Flow<List<AuditEvent>> = flow
        override suspend fun log(event: AuditEvent) = Unit
        override suspend fun clearAll() = Unit
    }

    private fun noOpGateway(
        reply: Pair<ConfirmationSource, String?>? = ConfirmationSource.ON_SCREEN_BUTTON to null
    ): StepAuthorizationGateway = object : StepAuthorizationGateway {
        override suspend fun chooseCandidate(
            task: AgentTask,
            step: TaskStep,
            tool: FridayTool,
            summary: String?,
            readBackPrompt: String?,
            candidates: List<ToolCandidate>
        ): ToolCandidate? = candidates.firstOrNull()

        override suspend fun requestConfirmation(
            task: AgentTask,
            step: TaskStep,
            tool: FridayTool,
            binding: AuthorizationBinding,
            readBackPrompt: String
        ): Pair<ConfirmationSource, String?>? = reply
    }

    @Test(expected = IllegalArgumentException::class)
    fun `TaskPlanner rejects cyclic DAG dependencies`() {
        val planner = TaskPlanner(CapabilityRegistry(ToolRegistry(emptySet())))
        val cyclicTask = AgentTask(
            id = "cyclic",
            goal = "Cycle",
            steps = listOf(
                TaskStep("s1", "a", buildJsonObject {}, dependencies = setOf("s2")),
                TaskStep("s2", "b", buildJsonObject {}, dependencies = setOf("s1"))
            )
        )
        planner.validateDagOrThrow(cyclicTask)
    }

    @Test
    fun `TaskExecutor serializes conflicting ResourceLocks and runs pipeline`() = runTest {
        val activeConcurrent = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val sharedLockTool = object : FridayTool {
            override val name: String = "screen_step"
            override val description: String = "Uses screen lock"
            override val jsonSchema: JsonObject = buildJsonObject { put("type", "object") }
            override val riskLevel: RiskLevel = RiskLevel.LOW
            override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
            override val requiredPermissions: List<String> = emptyList()
            override val timeoutMs: Long = 5_000L
            override val idempotent: Boolean = true
            override val resourceLocks: Set<ResourceLock> = setOf(ResourceLock.SCREEN_FOCUS)

            override suspend fun prepare(args: JsonObject): ToolPreparationResult = ToolPreparationResult(true, args)
            override suspend fun execute(args: JsonObject): ToolExecutionResult {
                val now = activeConcurrent.incrementAndGet()
                maxConcurrent.updateAndGet { prev -> maxOf(prev, now) }
                delay(40L)
                activeConcurrent.decrementAndGet()
                return ToolExecutionResult(true, """{"success":true}""", "Done")
            }

            override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
                ToolVerificationResult(true, "Verified")
        }

        val reg = ToolRegistry(setOf(sharedLockTool))
        val capReg = CapabilityRegistry(reg)
        val auth = AuthorizationEngine()
        val verifier = ResultVerifier()
        val planner = TaskPlanner(capReg)
        val recovery = RecoveryCoordinator(auth, capReg, verifier)
        val executor = TaskExecutor(
            capabilityRegistry = capReg,
            authorizationEngine = auth,
            observationEngine = ObservationEngine(),
            resultVerifier = verifier,
            recoveryCoordinator = recovery,
            taskPlanner = planner,
            auditLogger = FakeAuditLogger()
        )

        val task = planner.planFromToolCalls(
            goal = "Parallel wave with shared screen lock",
            calls = listOf(
                PlannedToolCall("c1", "screen_step", buildJsonObject {}),
                PlannedToolCall("c2", "screen_step", buildJsonObject {})
            ),
            constraints = TaskConstraints(allowConcurrentSafeSteps = true)
        )
        val report = executor.executeTask(task, ConfirmationRules(), noOpGateway())
        assertTrue(report.overallSuccess)
        assertEquals(1, maxConcurrent.get())
    }

    @Test
    fun `RecoveryCoordinator reconciles non-idempotent failures and live revision invalidates approvals`() = runTest {
        val reg = ToolRegistry(emptySet())
        val capReg = CapabilityRegistry(reg)
        val auth = AuthorizationEngine()
        val recovery = RecoveryCoordinator(auth, capReg, ResultVerifier())

        // Authorize step 2 at revision 1
        val bindingR1 = auth.createBinding(
            taskId = "task-rev",
            taskRevision = 1L,
            stepId = "s2",
            capabilityId = "send_sms",
            actionCategory = ActionCategory.SEND_MESSAGE,
            riskLevel = RiskLevel.HIGH,
            args = buildJsonObject { put("recipient_query", "Alice"); put("message", "Hi") },
            summary = "Send SMS to Alice",
            nowMs = 1_000L
        )
        val tokenR1 = (
            auth.authorize(
                binding = bindingR1,
                source = ConfirmationSource.ON_SCREEN_BUTTON,
                readBackCompleted = true,
                isAssistantSpeaking = false,
                nowMs = 1_100L
            ) as AuthorizationDecision.Approved
            ).token

        val task = AgentTask(
            id = "task-rev",
            goal = "Check status and SMS Alice",
            revision = 1L,
            status = TaskStatus.RUNNING,
            steps = listOf(
                TaskStep("s1", "set_torch", buildJsonObject { put("action", "on") }, status = StepStatus.COMPLETED),
                TaskStep(
                    "s2",
                    "send_sms",
                    buildJsonObject { put("recipient_query", "Alice"); put("message", "Hi") },
                    idempotent = false,
                    status = StepStatus.PENDING
                )
            )
        )

        // Non-idempotent step with ambiguous/timeout failure must reconcile first, never blindly retry
        val action = recovery.decideStepRecovery(
            task = task,
            step = task.steps[1],
            errorMessage = "provider timed out",
            repeatedFailureCountForStep = 1
        )
        assertTrue(action is RecoveryAction.ReconcileFirst)

        // Idempotent step with transient error retries up to budget, then aborts
        val retryable = TaskStep(
            id = "s_idem",
            capability = "set_torch",
            arguments = buildJsonObject {},
            idempotent = true,
            retryCount = 0
        )
        val retryAction = recovery.decideStepRecovery(task, retryable, "provider timed out", 1)
        assertTrue(retryAction is RecoveryAction.RetryStep)

        val repeatLimitHit = recovery.decideStepRecovery(
            task,
            retryable,
            "provider timed out",
            RecoveryCoordinator.MAX_REPEATED_IDENTICAL_FAILURES
        )
        assertTrue(repeatLimitHit is RecoveryAction.Abort)
        assertEquals(FailureCategory.PROVIDER_TIMEOUT, (repeatLimitHit as RecoveryAction.Abort).category)

        // Live revision increments revision, invalidates old approval, preserves completed s1
        val revisionOutcome = recovery.applyLiveRevision(
            task = task,
            revisedGoal = "SMS Bob instead",
            targetStepIds = setOf("s2")
        ) { step ->
            step.copy(arguments = buildJsonObject { put("recipient_query", "Bob"); put("message", "Hi") })
        }
        assertTrue(revisionOutcome.accepted)
        assertEquals(2L, revisionOutcome.updatedTask.revision)
        assertEquals(1, revisionOutcome.invalidatedApprovals)
        assertEquals(StepStatus.COMPLETED, revisionOutcome.updatedTask.steps[0].status)
        assertEquals(StepStatus.PENDING, revisionOutcome.updatedTask.steps[1].status)
        assertTrue(auth.validateBeforeExecute(bindingR1, tokenR1, nowMs = 1_200L) is AuthorizationDecision.Rejected)

        // Emergency stop cancels active task and revokes approvals
        val stopped = recovery.emergencyStop(revisionOutcome.updatedTask)
        assertEquals(TaskStatus.CANCELLED, stopped?.status)
        assertFalse(stopped?.steps?.any { it.status == StepStatus.PENDING } == true)
    }
}
