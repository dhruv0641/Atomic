package com.friday.assistant.system.automation

import android.content.Context
import androidx.work.*
import com.friday.assistant.core.automation.*
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout

@EntryPoint
@InstallIn(SingletonComponent::class)
interface AutomationDependencies {
    fun runner(): AndroidAutomationRuntime
    fun scheduler(): AutomationScheduler
    fun events(): AutomationEventMonitor
}

object AutomationWorkData {
    private val keys = setOf("rule", "instance", "revision", "at")
    fun encode(ref: AutomationWorkReference): Data {
        require(ref.isValid())
        val builder = Data.Builder().putString("rule", ref.ruleId).putString("instance", ref.instanceId)
            .putLong("revision", ref.revision).putLong("at", ref.plannedAtMs)
        ref.eventKey?.let { builder.putString("event", it) }
        return builder.build()
    }
    fun decode(data: Data): AutomationWorkReference? = runCatching {
        if (data.keyValueMap.keys != keys && data.keyValueMap.keys != keys + "event") return null
        AutomationWorkReference(data.getString("rule") ?: return null, data.getString("instance") ?: return null,
            data.getLong("revision", -1), data.getLong("at", -1), data.getString("event")).takeIf { it.isValid() }
    }.getOrNull()
}

class AutomationWorker @JvmOverloads constructor(
    context: Context, params: WorkerParameters,
    private val testRunner: AutomationJobRunner? = null
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val reference = AutomationWorkData.decode(inputData) ?: return Result.failure()
        val dependencies = if (testRunner == null) EntryPointAccessors.fromApplication(
            applicationContext, AutomationDependencies::class.java) else null
        return try {
            val outcome = withTimeout(30_000) { (testRunner ?: dependencies!!.runner()).run(reference) }
            if (outcome.disposition == AutomationJobDisposition.RETRY && runAttemptCount < 3) Result.retry()
            else Result.success(workDataOf("reason" to outcome.reasonCode.take(64)))
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) {
            // A process/transport exception may follow a committed action. Never replay it.
            Result.failure(workDataOf("reason" to "WORKER_FAILED"))
        } finally {
            if (dependencies != null) AutomationScheduler.enqueueReconciliation(applicationContext)
        }
    }
}

class AutomationReconcileWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val dependencies = EntryPointAccessors.fromApplication(applicationContext, AutomationDependencies::class.java)
        dependencies.scheduler().reconcile()
        dependencies.events().sampleAll()
        Result.success()
    } catch (cancelled: CancellationException) { throw cancelled
    } catch (_: Exception) { if (runAttemptCount < 3) Result.retry() else Result.failure() }
}
