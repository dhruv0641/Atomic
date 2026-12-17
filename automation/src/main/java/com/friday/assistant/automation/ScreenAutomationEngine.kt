package com.friday.assistant.automation

import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SecretRedactor
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.core.safety.ScreenControlPolicy
import com.friday.assistant.core.safety.UntrustedData
import com.friday.assistant.core.safety.UntrustedSource
import com.friday.assistant.core.safety.UntrustedText
import com.friday.assistant.settings.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

enum class ScreenActionType {
    READ_SCREEN,
    CLICK_NODE,
    INPUT_TEXT,
    SCROLL_FORWARD,
    SCROLL_BACKWARD,
    BACK,
    HOME
}

data class ScreenActionOutcome(
    val success: Boolean,
    val packageName: String? = null,
    val untrustedScreenContext: UntrustedData? = null,
    val message: String,
    val errorReason: String? = null
)

interface ScreenAutomationBridge {
    fun currentForegroundPackage(): String?
    fun readNodes(maxNodes: Int = 80): Pair<String?, List<UiNodeSummary>>
    fun performClick(targetTextOrId: String): Boolean
    fun performInputText(targetTextOrId: String?, text: String): Boolean
    fun performScroll(forward: Boolean): Boolean
    fun performGlobalBack(): Boolean
    fun performGlobalHome(): Boolean
}

/**
 * Code-enforced Accessibility automation coordinator.
 * - Rejects any screen inspection or action when the active app is hard-blocked OR not in the user's allowlist.
 * - Bounds every task to AutomationLimits (maxSteps=15, maxFailures=2).
 * - Wraps all extracted UI text as UntrustedData(SCREEN_UI_TREE) with instruction execution disabled.
 */
@Singleton
class ScreenAutomationEngine @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val auditLogger: AuditLogger
) {
    constructor(settingsRepository: SettingsRepository) : this(settingsRepository, NoOpAutomationAuditLogger)

    @Volatile
    private var bridge: ScreenAutomationBridge? = null

    private val _isAccessibilityConnected = MutableStateFlow(false)
    val isAccessibilityConnected: StateFlow<Boolean> = _isAccessibilityConnected.asStateFlow()

    private var limits = AutomationLimits()
    private var stepCount = 0
    private var consecutiveFailures = 0

    fun attachBridge(bridge: ScreenAutomationBridge) {
        this.bridge = bridge
        _isAccessibilityConnected.value = true
    }

    fun detachBridge() {
        this.bridge = null
        _isAccessibilityConnected.value = false
    }

    fun resetLimits(newLimits: AutomationLimits = AutomationLimits()) {
        limits = newLimits
        stepCount = 0
        consecutiveFailures = 0
    }

    fun isSensitiveUiTarget(target: String?): Boolean {
        if (target.isNullOrBlank()) return false
        val norm = target.trim().lowercase()
        return sensitiveKeywords.any { kw -> Regex("\\b$kw\\b").containsMatchIn(norm) }
    }

    suspend fun checkForegroundPermission(): Result<String> {
        val activeBridge = bridge
            ?: return Result.failure(
                IllegalStateException("Accessibility Service is not enabled. Enable Friday Screen Control in Android Accessibility Settings.")
            )
        val pkg = activeBridge.currentForegroundPackage()
            ?: return Result.failure(IllegalStateException("Unable to inspect foreground window package."))
        return validatePackageAllowed(pkg)
    }

    suspend fun validatePackageAllowed(packageName: String): Result<String> {
        if (ScreenControlPolicy.isHardBlocked(packageName)) {
            auditLogger?.log(
                AuditEvent(
                    category = "SCREEN_CONTROL",
                    action = "HARD_BLOCKED",
                    summary = "Refused screen automation on blocked package $packageName",
                    riskLevel = RiskLevel.HIGH,
                    outcome = "BLOCKED"
                )
            )
            return Result.failure(
                SecurityException("App '$packageName' is permanently blocked by Friday safety policy (banking/payment/auth/settings).")
            )
        }
        val allowlist = settingsRepository.settings.first().screenControlAllowlist
        if (!ScreenControlPolicy.isAutomationPermitted(packageName, allowlist)) {
            auditLogger?.log(
                AuditEvent(
                    category = "SCREEN_CONTROL",
                    action = "NOT_ALLOWLISTED",
                    summary = "Refused screen automation on non-allowlisted package $packageName",
                    riskLevel = RiskLevel.HIGH,
                    outcome = "BLOCKED"
                )
            )
            return Result.failure(
                SecurityException("App '$packageName' is not in your Screen Control Allowlist. Add it in Settings -> Screen Control Allowlist first.")
            )
        }
        return Result.success(packageName)
    }

    suspend fun executeStep(
        action: ScreenActionType,
        target: String? = null,
        text: String? = null
    ): ScreenActionOutcome {
        val activeBridge = bridge
            ?: return ScreenActionOutcome(
                success = false,
                message = "Accessibility Service is not enabled.",
                errorReason = "accessibility_disabled"
            )

        // Global navigation actions (BACK / HOME) do not expose UI text; still count against step budget
        if (action == ScreenActionType.BACK || action == ScreenActionType.HOME) {
            if (stepCount >= limits.maxSteps) {
                return limitExceededOutcome("Reached max ${limits.maxSteps} automation steps")
            }
            stepCount++
            val ok = if (action == ScreenActionType.BACK) activeBridge.performGlobalBack() else activeBridge.performGlobalHome()
            recordFailureState(ok)
            return ScreenActionOutcome(
                success = ok,
                message = if (ok) "Performed ${action.name.lowercase()}." else "Failed ${action.name.lowercase()}."
            )
        }

        if (stepCount >= limits.maxSteps) {
            return limitExceededOutcome("Reached max ${limits.maxSteps} automation steps")
        }
        if (consecutiveFailures >= limits.maxFailures) {
            return limitExceededOutcome("Stopped after ${limits.maxFailures} consecutive failures")
        }

        val (pkg, nodes) = activeBridge.readNodes()
        if (pkg.isNullOrBlank()) {
            recordFailureState(false)
            return ScreenActionOutcome(
                success = false,
                message = "Could not detect active window.",
                errorReason = "no_active_window"
            )
        }

        val permitted = validatePackageAllowed(pkg)
        if (permitted.isFailure) {
            return ScreenActionOutcome(
                success = false,
                packageName = pkg,
                message = permitted.exceptionOrNull()?.message ?: "Package not permitted",
                errorReason = "policy_blocked"
            )
        }

        stepCount++
        return when (action) {
            ScreenActionType.READ_SCREEN -> {
                val formatted = formatNodesAsText(pkg, nodes)
                val untrusted = UntrustedText.wrap(UntrustedSource.SCREEN_UI_TREE, formatted)
                recordFailureState(true)
                auditLogger?.log(
                    AuditEvent(
                        category = "SCREEN_CONTROL",
                        action = "READ_SCREEN",
                        summary = "Read ${nodes.size} UI nodes from allowlisted app $pkg",
                        riskLevel = RiskLevel.READ,
                        outcome = "SUCCESS"
                    )
                )
                ScreenActionOutcome(
                    success = true,
                    packageName = pkg,
                    untrustedScreenContext = untrusted,
                    message = "Read ${nodes.size} UI elements from $pkg."
                )
            }
            ScreenActionType.CLICK_NODE -> {
                val query = target?.trim().orEmpty()
                if (query.isEmpty()) {
                    recordFailureState(false)
                    return ScreenActionOutcome(false, pkg, message = "Missing target text or view id to click.")
                }
                val ok = activeBridge.performClick(query)
                recordFailureState(ok)
                auditLogger?.log(
                    AuditEvent(
                        category = "SCREEN_CONTROL",
                        action = "CLICK_NODE",
                        summary = "Click '$query' in $pkg -> $ok",
                        riskLevel = if (isSensitiveUiTarget(query)) RiskLevel.HIGH else RiskLevel.LOW,
                        outcome = if (ok) "SUCCESS" else "FAILED"
                    )
                )
                ScreenActionOutcome(
                    success = ok,
                    packageName = pkg,
                    message = if (ok) "Tapped '$query' in $pkg." else "Could not find clickable element matching '$query' in $pkg."
                )
            }
            ScreenActionType.INPUT_TEXT -> {
                val body = text.orEmpty()
                if (body.isBlank()) {
                    recordFailureState(false)
                    return ScreenActionOutcome(false, pkg, message = "Missing text to enter.")
                }
                val ok = activeBridge.performInputText(target?.trim(), body)
                recordFailureState(ok)
                auditLogger?.log(
                    AuditEvent(
                        category = "SCREEN_CONTROL",
                        action = "INPUT_TEXT",
                        summary = "Entered text into ${target ?: "focused field"} in $pkg -> $ok",
                        riskLevel = RiskLevel.LOW,
                        outcome = if (ok) "SUCCESS" else "FAILED"
                    )
                )
                ScreenActionOutcome(
                    success = ok,
                    packageName = pkg,
                    message = if (ok) "Entered text in $pkg." else "No editable field found matching '${target ?: "focused"}' in $pkg."
                )
            }
            ScreenActionType.SCROLL_FORWARD, ScreenActionType.SCROLL_BACKWARD -> {
                val forward = action == ScreenActionType.SCROLL_FORWARD
                val ok = activeBridge.performScroll(forward)
                recordFailureState(ok)
                ScreenActionOutcome(
                    success = ok,
                    packageName = pkg,
                    message = if (ok) "Scrolled ${if (forward) "down" else "up"} in $pkg." else "Screen is not scrollable in $pkg."
                )
            }
            else -> ScreenActionOutcome(true, pkg, message = "Done.")
        }
    }

    private fun recordFailureState(success: Boolean) {
        if (success) {
            consecutiveFailures = 0
        } else {
            consecutiveFailures++
        }
    }

    private fun limitExceededOutcome(reason: String): ScreenActionOutcome =
        ScreenActionOutcome(
            success = false,
            message = "$reason. Call resetLimits or start a new task.",
            errorReason = "limit_exceeded"
        )

    private fun formatNodesAsText(pkg: String, nodes: List<UiNodeSummary>): String {
        val sb = StringBuilder("package=$pkg\n")
        nodes.forEachIndexed { idx, n ->
            val parts = buildList {
                n.text?.takeIf { it.isNotBlank() }?.let { add("text=\"${SecretRedactor.redact(it)}\"") }
                n.contentDescription?.takeIf { it.isNotBlank() }?.let { add("desc=\"${SecretRedactor.redact(it)}\"") }
                n.viewId?.takeIf { it.isNotBlank() }?.let { add("id=$it") }
                if (n.clickable) add("clickable")
                if (n.editable) add("editable")
            }
            if (parts.isNotEmpty()) {
                sb.append("#").append(idx + 1).append(": ").append(parts.joinToString(" | ")).append('\n')
            }
        }
        return sb.toString().trim()
    }

    companion object {
        private val sensitiveKeywords = setOf(
            "send",
            "post",
            "publish",
            "pay",
            "buy",
            "purchase",
            "transfer",
            "delete",
            "remove",
            "uninstall",
            "install",
            "confirm",
            "submit",
            "checkout"
        )
    }
}
