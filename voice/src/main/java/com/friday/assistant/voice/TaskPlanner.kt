package com.friday.assistant.voice

import com.friday.assistant.core.orchestration.AgentTask
import com.friday.assistant.core.orchestration.Condition
import com.friday.assistant.core.orchestration.StepStatus
import com.friday.assistant.core.orchestration.TaskConstraints
import com.friday.assistant.core.orchestration.TaskStatus
import com.friday.assistant.core.orchestration.TaskStep
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.CapabilityRegistry
import com.friday.assistant.tools.router.IntentRouteDecision
import kotlinx.serialization.json.JsonObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class PlannedToolCall(
    val callId: String,
    val capabilityId: String,
    val arguments: JsonObject,
    val dependencies: Set<String> = emptySet(),
    val preconditions: List<Condition> = emptyList(),
    val postconditions: List<Condition> = emptyList()
)

/**
 * Builds and validates typed acyclic [AgentTask] DAGs from routed intents or provider tool proposals (P3-3, §9.2).
 */
@Singleton
class TaskPlanner @Inject constructor(
    private val capabilityRegistry: CapabilityRegistry
) {
    fun planFromLocalIntent(
        decision: IntentRouteDecision.LocalActionPlan,
        constraints: TaskConstraints = TaskConstraints(),
        sequentialChain: Boolean = false
    ): AgentTask {
        val taskId = UUID.randomUUID().toString()
        val nowMs = System.currentTimeMillis()
        var previousStepId: String? = null

        val steps = decision.steps.mapIndexed { index, spec ->
            val stepId = "step_${index + 1}"
            val capabilityMeta = capabilityRegistry.findCapability(spec.capabilityId)
            val tool = capabilityRegistry.findTool(spec.capabilityId)
            val prev = previousStepId
            val deps = if (sequentialChain && prev != null) {
                setOf(prev)
            } else {
                emptySet()
            }
            previousStepId = stepId

            TaskStep(
                id = stepId,
                capability = spec.capabilityId,
                arguments = spec.arguments,
                dependencies = deps,
                risk = capabilityMeta?.riskClassification ?: spec.riskLevel,
                actionCategory = capabilityMeta?.actionCategory ?: spec.actionCategory,
                preconditions = buildDefaultPreconditions(capabilityMeta?.requiredPermissions.orEmpty()),
                postconditions = listOf(
                    Condition(
                        id = "post_$stepId",
                        description = "Verify observable outcome of ${spec.capabilityId}",
                        type = "VERIFY_OUTCOME"
                    )
                ),
                timeoutMs = capabilityMeta?.timeoutMs ?: tool?.timeoutMs ?: 15_000L,
                idempotencyKey = "$taskId:r1:$stepId:${spec.capabilityId}",
                idempotent = capabilityMeta?.idempotent ?: tool?.idempotent ?: false,
                resourceLocks = capabilityMeta?.resourceLocks ?: tool?.resourceLocks ?: emptySet(),
                requiredPermissions = capabilityMeta?.requiredPermissions ?: tool?.requiredPermissions.orEmpty()
            )
        }

        val task = AgentTask(
            id = taskId,
            goal = decision.normalizedUtterance,
            revision = 1L,
            steps = steps,
            constraints = constraints,
            status = TaskStatus.PLANNED,
            createdAt = nowMs,
            updatedAt = nowMs
        )
        validateDagOrThrow(task)
        return task
    }

    fun planFromToolCalls(
        goal: String,
        calls: List<PlannedToolCall>,
        constraints: TaskConstraints = TaskConstraints()
    ): AgentTask {
        val taskId = UUID.randomUUID().toString()
        val nowMs = System.currentTimeMillis()
        val steps = calls.map { call ->
            val cap = capabilityRegistry.findCapability(call.capabilityId)
            val tool = capabilityRegistry.findTool(call.capabilityId)
            TaskStep(
                id = call.callId,
                capability = call.capabilityId,
                arguments = call.arguments,
                dependencies = call.dependencies,
                risk = cap?.riskClassification ?: tool?.riskLevel ?: RiskLevel.HIGH,
                actionCategory = cap?.actionCategory ?: tool?.actionCategory ?: ActionCategory.PLUGIN_TOOL,
                preconditions = call.preconditions.ifEmpty {
                    buildDefaultPreconditions(cap?.requiredPermissions.orEmpty())
                },
                postconditions = call.postconditions.ifEmpty {
                    listOf(
                        Condition(
                            id = "post_${call.callId}",
                            description = "Verify outcome of ${call.capabilityId}",
                            type = "VERIFY_OUTCOME"
                        )
                    )
                },
                timeoutMs = cap?.timeoutMs ?: tool?.timeoutMs ?: 15_000L,
                idempotencyKey = "$taskId:r1:${call.callId}:${call.capabilityId}",
                idempotent = cap?.idempotent ?: tool?.idempotent ?: false,
                resourceLocks = cap?.resourceLocks ?: tool?.resourceLocks ?: emptySet(),
                requiredPermissions = cap?.requiredPermissions ?: tool?.requiredPermissions.orEmpty()
            )
        }

        val task = AgentTask(
            id = taskId,
            goal = goal,
            revision = 1L,
            steps = steps,
            constraints = constraints,
            status = TaskStatus.PLANNED,
            createdAt = nowMs,
            updatedAt = nowMs
        )
        validateDagOrThrow(task)
        return task
    }

    fun validateDagOrThrow(task: AgentTask) {
        val ids = task.steps.map { it.id }.toSet()
        require(ids.size == task.steps.size) { "Duplicate step IDs in task ${task.id}" }
        task.steps.forEach { step ->
            val unknown = step.dependencies.filterNot { it in ids }
            require(unknown.isEmpty()) {
                "Step ${step.id} references unknown dependencies: $unknown"
            }
            require(step.id !in step.dependencies) {
                "Step ${step.id} cannot depend on itself"
            }
        }

        // Kahn's algorithm cycle check
        val inDegree = task.steps.associate { it.id to it.dependencies.size }.toMutableMap()
        val dependents = mutableMapOf<String, MutableList<String>>()
        task.steps.forEach { step ->
            step.dependencies.forEach { dep ->
                dependents.getOrPut(dep) { mutableListOf() }.add(step.id)
            }
        }
        val queue = ArrayDeque(inDegree.filterValues { it == 0 }.keys)
        var visited = 0
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            visited++
            dependents[current]?.forEach { next ->
                val rem = (inDegree[next] ?: 0) - 1
                inDegree[next] = rem
                if (rem == 0) queue.addLast(next)
            }
        }
        require(visited == task.steps.size) {
            "Task ${task.id} contains a dependency cycle"
        }
    }

    fun findExecutableWave(task: AgentTask): List<TaskStep> {
        val completedIds = task.steps
            .filter { it.status == StepStatus.COMPLETED || it.status == StepStatus.SKIPPED }
            .map { it.id }
            .toSet()
        return task.steps.filter { step ->
            step.status == StepStatus.PENDING && step.dependencies.all { it in completedIds }
        }
    }

    private fun buildDefaultPreconditions(requiredPermissions: List<String>): List<Condition> =
        requiredPermissions.mapIndexed { idx, perm ->
            Condition(
                id = "perm_$idx",
                description = "Permission granted: $perm",
                type = "PERMISSION_GRANTED",
                targetKey = perm,
                expectedValue = "GRANTED"
            )
        }
}
