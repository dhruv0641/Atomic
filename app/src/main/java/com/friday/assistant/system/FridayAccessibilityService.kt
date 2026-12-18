package com.friday.assistant.system

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.friday.assistant.automation.ScreenAutomationBridge
import com.friday.assistant.automation.ScreenAutomationEngine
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
        // Passive; inspection only occurs when explicitly requested and package passes ScreenControlPolicy.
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

    override fun readNodes(maxNodes: Int): Pair<String?, List<UiNodeSummary>> {
        val root = rootInActiveWindow ?: return null to emptyList()
        val pkg = root.packageName?.toString()
        val result = mutableListOf<UiNodeSummary>()
        collectNodes(root, result, maxNodes)
        return pkg to result
    }

    override fun performClick(targetTextOrId: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val node = findMatchingNode(root, targetTextOrId) ?: return false
        var clickableNode: AccessibilityNodeInfo? = node
        while (clickableNode != null && !clickableNode.isClickable) {
            clickableNode = clickableNode.parent
        }
        return clickableNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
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
        maxNodes: Int
    ) {
        if (node == null || out.size >= maxNodes) return
        val text = node.text?.toString()?.takeIf { it.isNotBlank() }
        val desc = node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
        val viewId = node.viewIdResourceName?.takeIf { it.isNotBlank() }
        if (text != null || desc != null || node.isClickable || node.isEditable) {
            out += UiNodeSummary(
                viewId = viewId,
                text = text,
                contentDescription = desc,
                className = node.className?.toString(),
                clickable = node.isClickable,
                editable = node.isEditable
            )
        }
        for (i in 0 until node.childCount) {
            if (out.size >= maxNodes) break
            collectNodes(node.getChild(i), out, maxNodes)
        }
    }

    private fun findMatchingNode(
        root: AccessibilityNodeInfo,
        query: String,
        editableOnly: Boolean = false
    ): AccessibilityNodeInfo? {
        val norm = query.trim().lowercase()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val matchesText = cur.text?.toString()?.lowercase()?.contains(norm) == true
            val matchesDesc = cur.contentDescription?.toString()?.lowercase()?.contains(norm) == true
            val matchesId = cur.viewIdResourceName?.lowercase()?.contains(norm) == true
            if ((matchesText || matchesDesc || matchesId) && (!editableOnly || cur.isEditable)) {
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
            if (cur.isEditable) return cur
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
            if (cur.isScrollable) return cur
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
