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
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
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
    val errorReason: String? = null,
    val screenFingerprint: String? = null,
    val verifiedTransition: Boolean = false
)

interface ScreenAutomationBridge {
    fun currentForegroundPackage(): String?
    fun currentWindowId(): Int? = null
    fun currentWindowTitle(): String? = null
    fun readNodes(maxNodes: Int = 80): Pair<String?, List<UiNodeSummary>>
    fun performClick(targetTextOrId: String): Boolean
    fun performClickSelector(selector: SemanticSelector): Boolean =
        performClick(selector.viewId ?: selector.text ?: selector.contentDescription ?: selector.query.orEmpty())
    fun performInputText(targetTextOrId: String?, text: String): Boolean
    fun performScroll(forward: Boolean): Boolean
    fun performGlobalBack(): Boolean
    fun performGlobalHome(): Boolean
}

object SensitiveDialogDetector {
    private val sensitivePhrases = listOf(
        "enter otp",
        "one-time password",
        "one time password",
        "verification code",
        "upi pin",
        "enter pin",
        "enter password",
        "confirm payment",
        "authorize payment",
        "bank password",
        "cvv",
        "allow access to",
        "while using the app",
        "only this time",
        "activate device admin",
        "device administrator",
        "security warning",
        "recover account"
    )

    fun inspect(packageName: String?, nodes: List<UiNodeSummary>): SensitiveScreenDetection {
        if (ScreenControlPolicy.isHardBlocked(packageName)) {
            return SensitiveScreenDetection(true, "Hard-blocked sensitive package '$packageName'")
        }
        if (nodes.any { it.password }) {
            return SensitiveScreenDetection(true, "Password input field detected on screen")
        }
        for (node in nodes) {
            val combined = listOfNotNull(node.text, node.contentDescription, node.viewId)
                .joinToString(" ")
                .lowercase()
            val matched = sensitivePhrases.firstOrNull { combined.contains(it) }
            if (matched != null) {
                return SensitiveScreenDetection(true, "Sensitive dialog/prompt cue '$matched' detected")
            }
        }
        return SensitiveScreenDetection(false, null)
    }
}

/**
 * Semantic-selector-first Accessibility automation coordinator (P4-5, MASTER_IMPLEMENTATION §13).
 * - Always reacquires fresh nodes from the active window; never caches AccessibilityNodeInfo.
 * - Rejects hard-blocked or non-allowlisted packages and halts on sensitive dialogs (password/OTP/payment/permission).
 * - Bounds every workflow by maxSteps, maxFailures, and maxUnchangedObservations with duplicate-action protection.
 * - Uses AccessibilityEvent transition StateFlow waits instead of blind fixed sleeps.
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

    private val _latestTransition = MutableStateFlow<ScreenTransitionEvent?>(null)
    val latestTransition: StateFlow<ScreenTransitionEvent?> = _latestTransition.asStateFlow()

    private var limits = AutomationLimits()
    private var stepCount = 0
    private var consecutiveFailures = 0
    private var consecutiveUnchangedObservations = 0
    private var lastScreenFingerprint: String? = null
    private var lastActionSignature: String? = null

    fun attachBridge(bridge: ScreenAutomationBridge) {
        this.bridge = bridge
        _isAccessibilityConnected.value = true
    }

    fun detachBridge() {
        this.bridge = null
        _isAccessibilityConnected.value = false
        _latestTransition.value = null
    }

    fun onWindowTransition(event: ScreenTransitionEvent) {
        _latestTransition.value = event
    }

    fun resetLimits(newLimits: AutomationLimits = AutomationLimits()) {
        limits = newLimits
        stepCount = 0
        consecutiveFailures = 0
        consecutiveUnchangedObservations = 0
        lastScreenFingerprint = null
        lastActionSignature = null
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
            auditLogger.log(
                AuditEvent(
                    category = "SCREEN_CONTROL",
                    action = "HARD_BLOCKED",
                    summary = "Refused screen automation on blocked package $packageName",
                    riskLevel = RiskLevel.HIGH,
                    outcome = "BLOCKED"
                )
            )
            return Result.failure(
                SecurityException("App '$packageName' is permanently blocked by Friday safety policy (banking/payment/auth/settings/permissions).")
            )
        }
        val allowlist = settingsRepository.settings.first().screenControlAllowlist
        if (!ScreenControlPolicy.isAutomationPermitted(packageName, allowlist)) {
            auditLogger.log(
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

    suspend fun captureSemanticSnapshot(): Result<SemanticScreenSnapshot> {
        val activeBridge = bridge
            ?: return Result.failure(IllegalStateException("Accessibility Service is not enabled."))
        val (pkg, nodes) = activeBridge.readNodes()
        if (pkg.isNullOrBlank()) {
            return Result.failure(IllegalStateException("No active foreground window."))
        }
        val permitted = validatePackageAllowed(pkg)
        if (permitted.isFailure) {
            return Result.failure(permitted.exceptionOrNull() ?: SecurityException("Package blocked"))
        }
        val windowId = runCatching { activeBridge.currentWindowId() }.getOrNull()
        val windowTitle = runCatching { activeBridge.currentWindowTitle() }.getOrNull()
        val sensitive = SensitiveDialogDetector.inspect(pkg, nodes)
        val fingerprint = computeFingerprint(pkg, windowId, nodes)
        return Result.success(
            SemanticScreenSnapshot(
                packageName = pkg,
                windowId = windowId,
                windowTitle = windowTitle,
                fingerprint = fingerprint,
                nodes = nodes,
                sensitiveDetection = sensitive
            )
        )
    }

    suspend fun awaitWindowTransition(
        expectedPackage: String? = null,
        previousFingerprint: String? = null,
        timeoutMs: Long = 1_500L
    ): SemanticScreenSnapshot? {
        val activeBridge = bridge ?: return null
        val startSeq = _latestTransition.value?.timestampMs ?: 0L
        withTimeoutOrNull(timeoutMs) {
            latestTransition.first { event ->
                event != null &&
                    event.timestampMs > startSeq &&
                    (expectedPackage == null || event.packageName == expectedPackage)
            }
        }
        val snapshot = captureSemanticSnapshot().getOrNull() ?: return null
        if (previousFingerprint != null && snapshot.fingerprint == previousFingerprint) {
            // One additional bounded event wait if window content hasn't settled yet
            val retrySeq = _latestTransition.value?.timestampMs ?: 0L
            withTimeoutOrNull((timeoutMs / 2).coerceAtLeast(150L)) {
                latestTransition.first { it != null && it.timestampMs > retrySeq }
            }
            return captureSemanticSnapshot().getOrNull()
        }
        return snapshot
    }

    fun findMatchingNodes(
        packageName: String?,
        nodes: List<UiNodeSummary>,
        selector: SemanticSelector
    ): List<UiNodeSummary> {
        val query = selector.query?.trim().orEmpty()
        val expandedQueries = if (query.isNotEmpty()) {
            AppCompatibilityMatrix.expandSelectorAliases(packageName, query) + selector.localizedAliases
        } else {
            selector.localizedAliases
        }.map { it.lowercase() }.distinct()

        return nodes.filter { node ->
            if (!node.enabled) return@filter false
            if (selector.editableOnly && !node.editable) return@filter false
            if (selector.clickableOnly && !node.clickable) return@filter false
            if (selector.role != null && node.role?.contains(selector.role, ignoreCase = true) != true &&
                node.className?.contains(selector.role, ignoreCase = true) != true
            ) {
                return@filter false
            }
            val matchesExplicitViewId = selector.viewId?.let { id ->
                node.viewId?.contains(id, ignoreCase = true) == true
            } ?: true
            val matchesExplicitText = selector.text?.let { t ->
                node.text?.contains(t, ignoreCase = true) == true
            } ?: true
            val matchesExplicitDesc = selector.contentDescription?.let { d ->
                node.contentDescription?.contains(d, ignoreCase = true) == true
            } ?: true
            if (!matchesExplicitViewId || !matchesExplicitText || !matchesExplicitDesc) {
                return@filter false
            }
            if (expandedQueries.isEmpty()) return@filter true

            val nodeStrings = listOfNotNull(node.viewId, node.text, node.contentDescription)
                .map { it.lowercase() }
            expandedQueries.any { q -> nodeStrings.any { s -> s.contains(q) } }
        }
    }

    suspend fun executeStep(
        action: ScreenActionType,
        target: String? = null,
        text: String? = null,
        expectedPackage: String? = null,
        selector: SemanticSelector? = null
    ): ScreenActionOutcome {
        val activeBridge = bridge
            ?: return ScreenActionOutcome(
                success = false,
                message = "Accessibility Service is not enabled.",
                errorReason = "accessibility_disabled"
            )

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

        if (!expectedPackage.isNullOrBlank() && !pkg.equals(expectedPackage, ignoreCase = true)) {
            auditLogger.log(
                AuditEvent(
                    category = "SCREEN_CONTROL",
                    action = "UNEXPECTED_SCREEN",
                    summary = "Expected foreground package '$expectedPackage' but observed '$pkg'",
                    riskLevel = RiskLevel.HIGH,
                    outcome = "BLOCKED"
                )
            )
            return ScreenActionOutcome(
                success = false,
                packageName = pkg,
                message = "Stopped because active app changed unexpectedly to '$pkg'.",
                errorReason = "unexpected_screen"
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

        val sensitive = SensitiveDialogDetector.inspect(pkg, nodes)
        if (sensitive.isSensitive) {
            auditLogger.log(
                AuditEvent(
                    category = "SCREEN_CONTROL",
                    action = "SENSITIVE_DIALOG_HALT",
                    summary = "Halted automation in $pkg: ${sensitive.reason}",
                    riskLevel = RiskLevel.HIGH,
                    outcome = "BLOCKED"
                )
            )
            return ScreenActionOutcome(
                success = false,
                packageName = pkg,
                message = "Halted screen control for safety: ${sensitive.reason}. Please handle this screen manually.",
                errorReason = "sensitive_screen_detected"
            )
        }

        val windowId = runCatching { activeBridge.currentWindowId() }.getOrNull()
        val fingerprint = computeFingerprint(pkg, windowId, nodes)
        val actionSig = "${action.name}|${target.orEmpty()}|${text.orEmpty()}|$fingerprint"
        if (action != ScreenActionType.READ_SCREEN) {
            if (actionSig == lastActionSignature) {
                return limitExceededOutcome("Stopped duplicate action on unchanged screen")
            }
            if (lastScreenFingerprint == fingerprint) {
                consecutiveUnchangedObservations++
                if (consecutiveUnchangedObservations >= limits.maxUnchangedObservations) {
                    return limitExceededOutcome("Stopped after ${limits.maxUnchangedObservations} unchanged screen observations")
                }
            } else {
                consecutiveUnchangedObservations = 0
            }
        } else if (lastScreenFingerprint != fingerprint) {
            consecutiveUnchangedObservations = 0
        }
        lastScreenFingerprint = fingerprint
        lastActionSignature = actionSig

        stepCount++
        return when (action) {
            ScreenActionType.READ_SCREEN -> {
                val formatted = formatNodesAsText(pkg, nodes, fingerprint)
                val untrusted = UntrustedText.wrap(UntrustedSource.SCREEN_UI_TREE, formatted)
                recordFailureState(true)
                auditLogger.log(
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
                    message = "Read ${nodes.size} UI elements from $pkg.",
                    screenFingerprint = fingerprint
                )
            }
            ScreenActionType.CLICK_NODE -> {
                val effectiveSelector = selector ?: SemanticSelector(query = target?.trim())
                val queryLabel = effectiveSelector.query
                    ?: effectiveSelector.text
                    ?: effectiveSelector.contentDescription
                    ?: effectiveSelector.viewId
                    ?: ""
                if (queryLabel.isBlank()) {
                    recordFailureState(false)
                    return ScreenActionOutcome(false, pkg, message = "Missing target text or view id to click.")
                }

                // Semantic node verification & disambiguation check before acting
                val matchingNodes = findMatchingNodes(pkg, nodes, effectiveSelector)
                val exactOrClickable = matchingNodes.filter { it.clickable }
                if (exactOrClickable.size > 1 && exactOrClickable.mapNotNull { it.viewId ?: it.text }.distinct().size > 1) {
                    val distinctLabels = exactOrClickable.mapNotNull { it.text ?: it.contentDescription ?: it.viewId }.distinct()
                    if (distinctLabels.size > 1 && distinctLabels.none { it.equals(queryLabel, ignoreCase = true) }) {
                        recordFailureState(false)
                        return ScreenActionOutcome(
                            success = false,
                            packageName = pkg,
                            message = "Ambiguous target '$queryLabel' matches multiple controls: ${distinctLabels.take(3).joinToString()}.",
                            errorReason = "ambiguous_target",
                            screenFingerprint = fingerprint
                        )
                    }
                }

                val aliases = AppCompatibilityMatrix.expandSelectorAliases(pkg, queryLabel)
                var ok = false
                for (candidate in aliases) {
                    if (activeBridge.performClickSelector(effectiveSelector.copy(query = candidate))) {
                        ok = true
                        break
                    }
                }
                recordFailureState(ok)
                val postSnapshot = if (ok) awaitWindowTransition(expectedPackage = pkg, previousFingerprint = fingerprint, timeoutMs = 450L) else null
                val changed = postSnapshot != null && postSnapshot.fingerprint != fingerprint
                auditLogger.log(
                    AuditEvent(
                        category = "SCREEN_CONTROL",
                        action = "CLICK_NODE",
                        summary = "Click '$queryLabel' in $pkg -> $ok (changed=$changed)",
                        riskLevel = if (isSensitiveUiTarget(queryLabel)) RiskLevel.HIGH else RiskLevel.LOW,
                        outcome = if (ok) "SUCCESS" else "FAILED"
                    )
                )
                ScreenActionOutcome(
                    success = ok,
                    packageName = pkg,
                    message = if (ok) "Tapped '$queryLabel' in $pkg." else "Could not find clickable element matching '$queryLabel' in $pkg.",
                    errorReason = if (ok) null else "node_not_found",
                    screenFingerprint = postSnapshot?.fingerprint ?: fingerprint,
                    verifiedTransition = changed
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
                auditLogger.log(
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
                    message = if (ok) "Entered text in $pkg." else "No editable field found matching '${target ?: "focused"}' in $pkg.",
                    errorReason = if (ok) null else "node_not_found",
                    screenFingerprint = fingerprint
                )
            }
            ScreenActionType.SCROLL_FORWARD, ScreenActionType.SCROLL_BACKWARD -> {
                val forward = action == ScreenActionType.SCROLL_FORWARD
                val ok = activeBridge.performScroll(forward)
                recordFailureState(ok)
                val postSnapshot = if (ok) awaitWindowTransition(expectedPackage = pkg, previousFingerprint = fingerprint, timeoutMs = 400L) else null
                ScreenActionOutcome(
                    success = ok,
                    packageName = pkg,
                    message = if (ok) "Scrolled ${if (forward) "down" else "up"} in $pkg." else "Screen is not scrollable in $pkg.",
                    screenFingerprint = postSnapshot?.fingerprint ?: fingerprint,
                    verifiedTransition = postSnapshot != null && postSnapshot.fingerprint != fingerprint
                )
            }
            else -> ScreenActionOutcome(true, pkg, message = "Done.", screenFingerprint = fingerprint)
        }
    }

    private fun computeFingerprint(pkg: String, windowId: Int?, nodes: List<UiNodeSummary>): String {
        val raw = buildString {
            append(pkg).append('|').append(windowId ?: -1).append('|').append(nodes.size)
            nodes.take(16).forEach { n ->
                append('|').append(n.viewId.orEmpty())
                    .append(':').append(n.text?.take(24).orEmpty())
                    .append(':').append(n.contentDescription?.take(24).orEmpty())
                    .append(':').append(n.clickable).append(n.editable)
            }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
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

    private fun formatNodesAsText(pkg: String, nodes: List<UiNodeSummary>, fingerprint: String): String {
        val sb = StringBuilder("package=$pkg | fingerprint=$fingerprint\n")
        nodes.forEachIndexed { idx, n ->
            val parts = buildList {
                n.role?.takeIf { it.isNotBlank() }?.let { add("role=$it") }
                n.text?.takeIf { it.isNotBlank() }?.let { add("text=\"${SecretRedactor.redact(it)}\"") }
                n.contentDescription?.takeIf { it.isNotBlank() }?.let { add("desc=\"${SecretRedactor.redact(it)}\"") }
                n.viewId?.takeIf { it.isNotBlank() }?.let { add("id=$it") }
                n.bounds?.let { b -> add("bounds=[${b.left},${b.top},${b.right},${b.bottom}]") }
                if (n.clickable) add("clickable")
                if (n.editable) add("editable")
                if (n.scrollable) add("scrollable")
                if (!n.enabled) add("disabled")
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
