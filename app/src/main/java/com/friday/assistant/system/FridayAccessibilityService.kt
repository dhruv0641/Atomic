package com.friday.assistant.system

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.friday.assistant.automation.AppCompatibilityMatrix
import com.friday.assistant.automation.ScreenAutomationBridge
import com.friday.assistant.automation.ScreenAutomationEngine
import com.friday.assistant.automation.ScreenTransitionEvent
import com.friday.assistant.automation.SemanticSelector
import com.friday.assistant.automation.UiBounds
import com.friday.assistant.automation.UiNodeSummary
import com.friday.assistant.core.logging.SafeLog
import dagger.hilt.android.EntryPointAccessors

class FridayAccessibilityService : AccessibilityService(), ScreenAutomationBridge {

    private val entryPoint: FridaySystemEntryPoint by lazy {
        EntryPointAccessors.fromApplication(applicationContext, FridaySystemEntryPoint::class.java)
    }

    private val engine: ScreenAutomationEngine by lazy { entryPoint.screenAutomationEngine() }
    private val bridgeState: AccessibilityBridgeState by lazy { entryPoint.accessibilityBridgeState() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        engine.attachBridge(this)
        bridgeState.onConnected()
        SafeLog.i(TAG, "FridayAccessibilityService connected (allowlist-only)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val type = event.eventType
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            engine.onWindowTransition(
                ScreenTransitionEvent(
                    packageName = event.packageName?.toString(),
                    windowId = event.windowId,
                    eventType = type
                )
            )
        }
    }

    override fun onInterrupt() {
        bridgeState.onInterrupted()
        SafeLog.w(TAG, "FridayAccessibilityService interrupted")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        engine.detachBridge()
        bridgeState.onDisconnected()
        SafeLog.w(TAG, "FridayAccessibilityService unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        engine.detachBridge()
        bridgeState.onDisconnected()
        super.onDestroy()
    }

    override fun currentForegroundPackage(): String? =
        rootInActiveWindow?.packageName?.toString()

    override fun currentWindowId(): Int? =
        rootInActiveWindow?.windowId

    override fun currentWindowTitle(): String? =
        runCatching { windows?.firstOrNull { it.isActive }?.title?.toString() }.getOrNull()

    override fun readNodes(maxNodes: Int): Pair<String?, List<UiNodeSummary>> {
        val root = rootInActiveWindow ?: return null to emptyList()
        val pkg = root.packageName?.toString()
        val result = mutableListOf<UiNodeSummary>()
        collectNodes(root, result, maxNodes, depth = 0)
        return pkg to result
    }

    override fun performClick(targetTextOrId: String): Boolean =
        performClickSelector(SemanticSelector(query = targetTextOrId))

    override fun performClickSelector(selector: SemanticSelector): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()
        val queries = buildList {
            selector.viewId?.let { add(it) }
            selector.text?.let { add(it) }
            selector.contentDescription?.let { add(it) }
            selector.query?.let { addAll(AppCompatibilityMatrix.expandSelectorAliases(pkg, it)) }
            addAll(selector.localizedAliases)
        }.map { it.trim() }.filter { it.isNotBlank() }.distinct()

        for (q in queries) {
            val node = findMatchingNode(
                root = root,
                query = q,
                editableOnly = selector.editableOnly,
                roleFilter = selector.role
            ) ?: continue
            var clickableNode: AccessibilityNodeInfo? = node
            while (clickableNode != null && !clickableNode.isClickable) {
                clickableNode = clickableNode.parent
            }
            if (clickableNode?.isEnabled == true &&
                clickableNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) {
                return true
            }
        }
        return false
    }

    override fun performInputText(targetTextOrId: String?, text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val targetNode = if (!targetTextOrId.isNullOrBlank()) {
            findMatchingNode(root, targetTextOrId, editableOnly = true)
        } else {
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?.takeIf { it.isEditable }
                ?: findFirstEditable(root)
        } ?: return false

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    override fun performScroll(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val scrollable = findFirstScrollable(root) ?: return false
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        return scrollable.performAction(action)
    }

    override fun performGlobalBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    override fun performGlobalHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    private fun collectNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<UiNodeSummary>,
        maxNodes: Int,
        depth: Int
    ) {
        if (node == null || out.size >= maxNodes) return
        val text = node.text?.toString()?.takeIf { it.isNotBlank() }
        val desc = node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
        val viewId = node.viewIdResourceName?.takeIf { it.isNotBlank() }
        val cls = node.className?.toString()
        val role = cls?.substringAfterLast('.')
        if (text != null || desc != null || node.isClickable || node.isEditable || node.isPassword) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            @Suppress("DEPRECATION")
            val checkedState = if (node.isCheckable) node.isChecked else null
            out += UiNodeSummary(
                viewId = viewId,
                text = if (node.isPassword) null else text,
                contentDescription = desc,
                className = cls,
                clickable = node.isClickable,
                editable = node.isEditable,
                role = role,
                bounds = UiBounds(rect.left, rect.top, rect.right, rect.bottom),
                enabled = node.isEnabled,
                checked = checkedState,
                scrollable = node.isScrollable,
                focused = node.isFocused,
                password = node.isPassword,
                depth = depth
            )
        }
        for (i in 0 until node.childCount) {
            if (out.size >= maxNodes) break
            collectNodes(node.getChild(i), out, maxNodes, depth + 1)
        }
    }

    private fun findMatchingNode(
        root: AccessibilityNodeInfo,
        query: String,
        editableOnly: Boolean = false,
        roleFilter: String? = null
    ): AccessibilityNodeInfo? {
        val norm = query.trim().lowercase()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val matchesText = cur.text?.toString()?.lowercase()?.contains(norm) == true
            val matchesDesc = cur.contentDescription?.toString()?.lowercase()?.contains(norm) == true
            val matchesId = cur.viewIdResourceName?.lowercase()?.contains(norm) == true
            val matchesRole = roleFilter == null ||
                cur.className?.toString()?.contains(roleFilter, ignoreCase = true) == true
            if (cur.isEnabled && (matchesText || matchesDesc || matchesId) && matchesRole && (!editableOnly || cur.isEditable)) {
                return cur
            }
            for (i in 0 until cur.childCount) {
                cur.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun findFirstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (cur.isEditable && cur.isEnabled) return cur
            for (i in 0 until cur.childCount) {
                cur.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun findFirstScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (cur.isScrollable && cur.isEnabled) return cur
            for (i in 0 until cur.childCount) {
                cur.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    companion object {
        private const val TAG = "FridayA11yService"
    }
}
