package com.friday.assistant.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

sealed interface BiometricAuthOutcome {
    data object Succeeded : BiometricAuthOutcome
    data object Cancelled : BiometricAuthOutcome
    data class Unavailable(val reason: String) : BiometricAuthOutcome
    data class Failed(val reason: String) : BiometricAuthOutcome
}

interface BiometricAuthorizer {
    fun isAvailable(): Boolean
    suspend fun authenticate(title: String, subtitle: String): BiometricAuthOutcome
}

object NoOpBiometricAuthorizer : BiometricAuthorizer {
    override fun isAvailable(): Boolean = false
    override suspend fun authenticate(title: String, subtitle: String): BiometricAuthOutcome =
        BiometricAuthOutcome.Unavailable("Biometric authorizer not configured")
}

data class AuthorizationBinding(
    val approvalId: String = UUID.randomUUID().toString(),
    val taskId: String,
    val taskRevision: Long,
    val stepId: String,
    val capabilityId: String,
    val actionCategory: ActionCategory,
    val riskLevel: RiskLevel,
    val normalizedTarget: String,
    val argsDigestSha256: String,
    val summary: String,
    val requiresBiometric: Boolean = false,
    val issuedAtMs: Long = System.currentTimeMillis(),
    val expiresAtMs: Long = issuedAtMs + AuthorizationEngine.DEFAULT_APPROVAL_TTL_MS
)

data class AuthorizationToken(
    val approvalId: String,
    val taskId: String,
    val taskRevision: Long,
    val normalizedTarget: String,
    val argsDigestSha256: String,
    val source: ConfirmationSource,
    val biometricVerified: Boolean,
    val approvedAtMs: Long,
    val expiresAtMs: Long
)

sealed interface AuthorizationDecision {
    data class Approved(val token: AuthorizationToken) : AuthorizationDecision
    data class Rejected(val reason: String) : AuthorizationDecision
}

/**
 * Deterministic action-bound authorization engine (§4, §9.3, §9.4, P3-6).
 *
 * Every sensitive approval is cryptographically bound to:
 * - `(taskId, taskRevision)` so live replanning or recipient swaps invalidate old approvals
 * - `normalizedTarget` (recipient / contact / destination / app)
 * - canonical SHA-256 digest of exact tool arguments
 * - strict TTL expiration and emergency-stop epoch
 * - optional `BiometricPrompt` verification when configured or requested for HIGH-risk actions
 */
@Singleton
class AuthorizationEngine internal constructor(
    initialBiometricAuthorizer: BiometricAuthorizer
) {
    @Inject
    constructor() : this(NoOpBiometricAuthorizer)

    private val biometricRef = AtomicReference(initialBiometricAuthorizer)
    private val activeTokens = ConcurrentHashMap<String, AuthorizationToken>()
    private val emergencyStopped = AtomicBoolean(false)

    fun registerBiometricAuthorizer(authorizer: BiometricAuthorizer) {
        biometricRef.set(authorizer)
    }

    fun isBiometricAvailable(): Boolean = biometricRef.get().isAvailable()

    fun resetEmergencyStop() {
        emergencyStopped.set(false)
    }

    fun createBinding(
        taskId: String,
        taskRevision: Long,
        stepId: String,
        capabilityId: String,
        actionCategory: ActionCategory,
        riskLevel: RiskLevel,
        args: JsonObject,
        summary: String,
        requiresBiometric: Boolean = false,
        ttlMs: Long = DEFAULT_APPROVAL_TTL_MS,
        nowMs: Long = System.currentTimeMillis()
    ): AuthorizationBinding {
        val normalizedTarget = normalizeTarget(capabilityId, args)
        val digest = computeArgsDigest(args)
        return AuthorizationBinding(
            taskId = taskId,
            taskRevision = taskRevision,
            stepId = stepId,
            capabilityId = capabilityId,
            actionCategory = actionCategory,
            riskLevel = riskLevel,
            normalizedTarget = normalizedTarget,
            argsDigestSha256 = digest,
            summary = summary,
            requiresBiometric = requiresBiometric,
            issuedAtMs = nowMs,
            expiresAtMs = nowMs + ttlMs.coerceAtLeast(1_000L)
        )
    }

    suspend fun authorize(
        binding: AuthorizationBinding,
        source: ConfirmationSource,
        readBackCompleted: Boolean,
        isAssistantSpeaking: Boolean,
        spokenPhrase: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): AuthorizationDecision {
        if (emergencyStopped.get()) {
            return AuthorizationDecision.Rejected("Emergency stop is active; all approvals invalidated")
        }
        if (nowMs > binding.expiresAtMs) {
            return AuthorizationDecision.Rejected("Authorization request expired")
        }
        val policyEval = ConfirmationPolicy.evaluateConfirmation(
            request = ConfirmationRequest(
                actionCategory = binding.actionCategory,
                riskLevel = binding.riskLevel,
                summary = binding.summary,
                readBackCompleted = readBackCompleted,
                isAssistantSpeaking = isAssistantSpeaking
            ),
            source = source,
            spokenPhrase = spokenPhrase
        )
        if (policyEval is ConfirmationDecision.Rejected) {
            return AuthorizationDecision.Rejected(policyEval.reason)
        }

        var biometricOk = false
        if (binding.requiresBiometric) {
            val authorizer = biometricRef.get()
            if (!authorizer.isAvailable()) {
                return AuthorizationDecision.Rejected("Biometric verification required but unavailable")
            }
            when (
                val bioResult = authorizer.authenticate(
                    title = "Confirm ${binding.capabilityId}",
                    subtitle = binding.summary
                )
            ) {
                BiometricAuthOutcome.Succeeded -> biometricOk = true
                BiometricAuthOutcome.Cancelled ->
                    return AuthorizationDecision.Rejected("Biometric verification cancelled")
                is BiometricAuthOutcome.Unavailable ->
                    return AuthorizationDecision.Rejected(bioResult.reason)
                is BiometricAuthOutcome.Failed ->
                    return AuthorizationDecision.Rejected(bioResult.reason)
            }
        }

        val token = AuthorizationToken(
            approvalId = binding.approvalId,
            taskId = binding.taskId,
            taskRevision = binding.taskRevision,
            normalizedTarget = binding.normalizedTarget,
            argsDigestSha256 = binding.argsDigestSha256,
            source = source,
            biometricVerified = biometricOk,
            approvedAtMs = nowMs,
            expiresAtMs = binding.expiresAtMs
        )
        activeTokens[token.approvalId] = token
        return AuthorizationDecision.Approved(token)
    }

    fun validateBeforeExecute(
        binding: AuthorizationBinding,
        token: AuthorizationToken?,
        nowMs: Long = System.currentTimeMillis()
    ): AuthorizationDecision {
        if (emergencyStopped.get()) {
            return AuthorizationDecision.Rejected("Emergency stop active")
        }
        if (token == null) {
            return AuthorizationDecision.Rejected("Missing authorization token")
        }
        val stored = activeTokens[token.approvalId]
            ?: return AuthorizationDecision.Rejected("Authorization token revoked or expired")
        if (stored.taskId != binding.taskId) {
            return AuthorizationDecision.Rejected("Authorization bound to different task")
        }
        if (stored.taskRevision != binding.taskRevision) {
            return AuthorizationDecision.Rejected("Authorization invalidated by task revision (${stored.taskRevision} != ${binding.taskRevision})")
        }
        if (stored.normalizedTarget != binding.normalizedTarget) {
            return AuthorizationDecision.Rejected("Authorization target mismatch (${stored.normalizedTarget} != ${binding.normalizedTarget})")
        }
        if (stored.argsDigestSha256 != binding.argsDigestSha256) {
            return AuthorizationDecision.Rejected("Authorization arguments digest mismatch")
        }
        if (nowMs > stored.expiresAtMs || nowMs > binding.expiresAtMs) {
            activeTokens.remove(stored.approvalId)
            return AuthorizationDecision.Rejected("Authorization token expired")
        }
        if (binding.requiresBiometric && !stored.biometricVerified) {
            return AuthorizationDecision.Rejected("Biometric verification missing for sensitive action")
        }
        return AuthorizationDecision.Approved(stored)
    }

    fun invalidateForTaskRevision(taskId: String, newRevision: Long): Int {
        var removed = 0
        val iter = activeTokens.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next().value
            if (entry.taskId == taskId && entry.taskRevision < newRevision) {
                iter.remove()
                removed++
            }
        }
        return removed
    }

    fun revokeTask(taskId: String): Int {
        var removed = 0
        val iter = activeTokens.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value.taskId == taskId) {
                iter.remove()
                removed++
            }
        }
        return removed
    }

    fun emergencyStopInvalidateAll(): Int {
        emergencyStopped.set(true)
        val count = activeTokens.size
        activeTokens.clear()
        return count
    }

    fun activeTokenCount(): Int = activeTokens.size

    companion object {
        const val DEFAULT_APPROVAL_TTL_MS = 120_000L

        private val TARGET_KEYS = listOf(
            "phone_number",
            "recipient_query",
            "recipient",
            "contact_query",
            "to",
            "email",
            "target",
            "query",
            "app_name",
            "destination",
            "file_path",
            "uri",
            "title"
        )

        fun normalizeTarget(capabilityId: String, args: JsonObject): String {
            for (k in TARGET_KEYS) {
                val prim = args[k] as? JsonPrimitive ?: continue
                val text = prim.content.trim().lowercase()
                if (text.isNotEmpty()) return "$capabilityId:$k=$text"
            }
            return "$capabilityId:none"
        }

        fun computeArgsDigest(args: JsonObject): String {
            val canonical = canonicalize(args)
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        private fun canonicalize(element: JsonElement): String = when (element) {
            is JsonObject -> element.entries
                .sortedBy { it.key }
                .joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
                    "\"${escape(k)}\":${canonicalize(v)}"
                }
            is JsonArray -> element.joinToString(prefix = "[", postfix = "]", separator = ",") {
                canonicalize(it)
            }
            is JsonPrimitive -> if (element.isString) {
                "\"${escape(element.content)}\""
            } else {
                element.content
            }
            JsonNull -> "null"
        }

        private fun escape(raw: String): String = raw
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
    }
}
