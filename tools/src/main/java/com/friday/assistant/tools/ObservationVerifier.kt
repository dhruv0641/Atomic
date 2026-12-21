package com.friday.assistant.tools

import android.content.Context
import android.media.AudioManager
import android.os.PowerManager
import com.friday.assistant.automation.NotificationStore
import com.friday.assistant.automation.ScreenAutomationEngine
import com.friday.assistant.core.orchestration.FailureCategory
import com.friday.assistant.core.orchestration.OutcomeStage
import com.friday.assistant.core.orchestration.TaskStep
import com.friday.assistant.core.orchestration.VerificationEvidence
import com.friday.assistant.core.safety.ActionCategory
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

data class PrePostObservation(
    val timestampMs: Long = System.currentTimeMillis(),
    val musicVolume: Int? = null,
    val ringVolume: Int? = null,
    val alarmVolume: Int? = null,
    val isMusicMuted: Boolean? = null,
    val isInteractiveScreen: Boolean? = null,
    val activeNotificationCount: Int? = null,
    val accessibilityConnected: Boolean = false
)

/**
 * Captures lightweight, deterministic device/screen/store observations before & after step execution
 * without blind fixed sleeps (P3-5, §9.3).
 */
@Singleton
class ObservationEngine private constructor(
    private val context: Context?,
    private val notificationStore: NotificationStore?,
    private val screenAutomationEngine: ScreenAutomationEngine?,
    @Suppress("UNUSED_PARAMETER") marker: Boolean
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        notificationStore: NotificationStore,
        screenAutomationEngine: ScreenAutomationEngine
    ) : this(
        context = context,
        notificationStore = notificationStore,
        screenAutomationEngine = screenAutomationEngine,
        marker = true
    )

    constructor() : this(
        context = null,
        notificationStore = null,
        screenAutomationEngine = null,
        marker = true
    )

    fun observeNow(): PrePostObservation {
        val am = context?.let { runCatching { it.getSystemService(AudioManager::class.java) }.getOrNull() }
        val pm = context?.let { runCatching { it.getSystemService(PowerManager::class.java) }.getOrNull() }
        return PrePostObservation(
            timestampMs = System.currentTimeMillis(),
            musicVolume = am?.let { runCatching { it.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() },
            ringVolume = am?.let { runCatching { it.getStreamVolume(AudioManager.STREAM_RING) }.getOrNull() },
            alarmVolume = am?.let { runCatching { it.getStreamVolume(AudioManager.STREAM_ALARM) }.getOrNull() },
            isMusicMuted = am?.let { runCatching { it.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrNull() },
            isInteractiveScreen = pm?.let { runCatching { it.isInteractive }.getOrNull() },
            activeNotificationCount = notificationStore?.notifications?.value?.size,
            accessibilityConnected = screenAutomationEngine?.isAccessibilityConnected?.value == true
        )
    }
}

/**
 * Enforces externally observable outcome evidence (P3-5, §9.3).
 * Never inflates a handoff or unverified exit into "DELIVERED" or confirmed completion.
 */
@Singleton
class ResultVerifier private constructor(
    private val notificationStore: NotificationStore?,
    @Suppress("UNUSED_PARAMETER") marker: Boolean
) {
    @Inject
    constructor(notificationStore: NotificationStore) : this(
        notificationStore = notificationStore,
        marker = true
    )

    constructor() : this(
        notificationStore = null,
        marker = true
    )

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun verifyStep(
        step: TaskStep,
        tool: FridayTool,
        preObservation: PrePostObservation,
        executionResult: ToolExecutionResult,
        postObservation: PrePostObservation
    ): VerificationEvidence {
        val nowMs = System.currentTimeMillis()
        if (!executionResult.success) {
            return VerificationEvidence(
                verified = false,
                stage = OutcomeStage.FAILED,
                detail = executionResult.spokenSummary,
                observableSource = "tool_execution",
                timestampMs = nowMs,
                needsReconciliation = false
            )
        }

        val toolVerify = runCatching { tool.verify(executionResult) }
            .getOrElse { err ->
                return VerificationEvidence(
                    verified = false,
                    stage = OutcomeStage.AMBIGUOUS,
                    detail = "Verification error: ${err.message ?: "unknown"}",
                    observableSource = "tool_verify_exception",
                    timestampMs = nowMs,
                    needsReconciliation = true
                )
            }

        val parsedOutput = runCatching { json.parseToJsonElement(executionResult.outputJson).jsonObject }.getOrNull()

        // Volume tool: confirm actual AudioManager stream matches where observable
        if (step.capability == "control_volume" && postObservation.musicVolume != null && parsedOutput != null) {
            val expectedStream = parsedOutput["stream"]?.jsonPrimitive?.content
            val reportedVolume = parsedOutput["volume"]?.jsonPrimitive?.intOrNull
            if (expectedStream == "media" && reportedVolume != null && postObservation.musicVolume != reportedVolume) {
                return VerificationEvidence(
                    verified = false,
                    stage = OutcomeStage.AMBIGUOUS,
                    detail = "AudioManager media volume is ${postObservation.musicVolume}, expected $reportedVolume",
                    observableSource = "audio_manager",
                    timestampMs = nowMs,
                    needsReconciliation = true
                )
            }
        }

        // Notification DirectReply: verify action-bound receipt in NotificationStore when store is injected
        if (step.capability == "reply_notification" && notificationStore != null) {
            val notifKey = parsedOutput?.get("notificationKey")?.jsonPrimitive?.content
            if (!notifKey.isNullOrBlank()) {
                val receipt = notificationStore.getReplyReceiptForKey(notifKey, minSentAtMs = preObservation.timestampMs - 1_000L)
                if (receipt == null) {
                    return VerificationEvidence(
                        verified = false,
                        stage = OutcomeStage.AMBIGUOUS,
                        detail = "Direct Reply receipt missing in NotificationStore for $notifKey",
                        observableSource = "notification_store_receipt",
                        timestampMs = nowMs,
                        needsReconciliation = true
                    )
                }
            }
        }

        // Communication / Intent handoff tools: NEVER claim DELIVERED from tool return alone (§9.3)
        val stage = when {
            !toolVerify.verified -> OutcomeStage.AMBIGUOUS
            step.actionCategory == ActionCategory.SEND_MESSAGE || step.actionCategory == ActionCategory.POST_SOCIAL -> {
                val acceptedByProvider = parsedOutput?.get("acceptedByProvider")?.jsonPrimitive?.booleanOrNull == true
                val remoteInputSent = parsedOutput?.get("remoteInputSent")?.jsonPrimitive?.booleanOrNull == true ||
                    step.capability == "reply_notification"
                val smsDispatched = step.capability == "send_sms" &&
                    parsedOutput?.get("dispatchedToCarrier")?.jsonPrimitive?.booleanOrNull == true
                when {
                    acceptedByProvider -> OutcomeStage.ACCEPTED
                    remoteInputSent || smsDispatched -> OutcomeStage.SUBMITTED
                    else -> OutcomeStage.HANDOFF
                }
            }
            step.actionCategory == ActionCategory.CALL ||
                step.capability == "navigate_to" ||
                step.capability == "open_app" -> OutcomeStage.HANDOFF
            else -> OutcomeStage.VERIFIED
        }

        return VerificationEvidence(
            verified = toolVerify.verified && stage.isConfirmedSuccess,
            stage = stage,
            detail = buildString {
                append(toolVerify.detail)
                if (stage == OutcomeStage.HANDOFF) {
                    append(" [stage=HANDOFF]")
                } else if (stage == OutcomeStage.SUBMITTED) {
                    append(" [stage=SUBMITTED]")
                }
            },
            observableSource = if (preObservation != postObservation) "device_and_tool_verify" else "tool_verify",
            timestampMs = nowMs,
            needsReconciliation = !toolVerify.verified
        )
    }

    fun inferFailureCategory(
        errorMessage: String?,
        evidence: VerificationEvidence? = null
    ): FailureCategory {
        if (evidence?.stage == OutcomeStage.AMBIGUOUS || evidence?.needsReconciliation == true) {
            return FailureCategory.UNKNOWN_EXTERNAL_OUTCOME
        }
        val msg = errorMessage?.lowercase().orEmpty()
        return when {
            msg.contains("permission") || msg.contains("securityexception") -> FailureCategory.PERMISSION_DENIED
            msg.contains("401") || msg.contains("unauthorized") || msg.contains("expired") -> FailureCategory.AUTHENTICATION_EXPIRED
            msg.contains("network") || msg.contains("offline") || msg.contains("unresolved") || msg.contains("connect") ->
                FailureCategory.NETWORK_UNAVAILABLE
            msg.contains("timeout") || msg.contains("timed out") -> FailureCategory.PROVIDER_TIMEOUT
            msg.contains("429") || msg.contains("rate limit") || msg.contains("quota") -> FailureCategory.RATE_LIMIT
            msg.contains("not installed") || msg.contains("no app") -> FailureCategory.MISSING_APPLICATION
            msg.contains("ui changed") || msg.contains("node not found") -> FailureCategory.APPLICATION_UI_CHANGED
            msg.contains("ambiguous") || msg.contains("multiple") -> FailureCategory.AMBIGUOUS_ENTITY
            msg.contains("stale") || msg.contains("revision") -> FailureCategory.STALE_CONTEXT
            msg.contains("argument") || msg.contains("missing required") || msg.contains("invalid") ->
                FailureCategory.INVALID_TOOL_ARGUMENTS
            msg.contains("microphone") || msg.contains("audiorecord") -> FailureCategory.UNAVAILABLE_MICROPHONE
            msg.contains("bluetooth") || msg.contains("audio route") -> FailureCategory.AUDIO_ROUTE_CHANGED
            msg.contains("locked") || msg.contains("keyguard") -> FailureCategory.DEVICE_LOCKED
            msg.contains("thermal") || msg.contains("overheat") -> FailureCategory.THERMAL_LIMITATION
            msg.contains("outofmemory") || msg.contains("low memory") -> FailureCategory.INSUFFICIENT_MEMORY
            msg.contains("partial") -> FailureCategory.PARTIAL_EXECUTION
            msg.contains("policy") || msg.contains("blocked") || msg.contains("rejected") -> FailureCategory.POLICY_DENIAL
            msg.contains("unsupported") || msg.contains("not registered") -> FailureCategory.UNSUPPORTED_CAPABILITY
            else -> FailureCategory.UNKNOWN_EXTERNAL_OUTCOME
        }
    }
}
