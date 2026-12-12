package com.jarvis.assistant.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Accessibility Service giving KALL real screen-reading, touch/click UI automation,
 * scrolling, typing, WhatsApp Send button verification, and screen-lock capabilities.
 */
class KallAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: KallAccessibilityService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(context, KallAccessibilityService::class.java).flattenToString()
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabled)
            while (splitter.hasNext()) {
                if (splitter.next().equals(expected, ignoreCase = true)) {
                    return true
                }
            }
            return false
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Event-driven updates handled on demand via rootInActiveWindow
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun lockScreenNow(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else {
            false
        }
    }

    fun performGlobal(action: Int): Boolean = performGlobalAction(action)

    fun readScreenText(maxItems: Int = 20): String {
        val root = rootInActiveWindow ?: return ""
        val items = linkedSetOf<String>()
        collectReadableText(root, items, maxItems)
        return items.joinToString(", ")
    }

    private fun collectReadableText(
        node: AccessibilityNodeInfo?,
        out: MutableSet<String>,
        maxItems: Int
    ) {
        if (node == null || out.size >= maxItems) return
        val label = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        if (!label.isNullOrBlank() && label.length <= 80) {
            out.add(label)
        }
        for (i in 0 until node.childCount) {
            if (out.size >= maxItems) break
            collectReadableText(node.getChild(i), out, maxItems)
        }
    }

    /**
     * Waits up to timeoutMs for WhatsApp's active window and clicks its Send button,
     * returning true only if the click actually succeeded.
     */
    suspend fun clickWhatsAppSendButton(timeoutMs: Long = 3000L): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            val root = rootInActiveWindow
            val pkg = root?.packageName?.toString().orEmpty()
            if (root != null && (pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b")) {
                val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send").firstOrNull()
                    ?: root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/send").firstOrNull()
                val sendNode = byId ?: findMatchingNode(root, "send", exact = true)
                if (sendNode != null && sendNode.isEnabled) {
                    var clickable: AccessibilityNodeInfo? = sendNode
                    while (clickable != null && !clickable.isClickable) {
                        clickable = clickable.parent
                    }
                    val target = clickable ?: sendNode
                    if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true
                    }
                }
            }
            kotlinx.coroutines.delay(300)
        }
        return false
    }

    fun clickNodeByText(targetText: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val needle = targetText.trim().lowercase()
        if (needle.isEmpty()) return false
        val exact = findMatchingNode(root, needle, exact = true)
            ?: findMatchingNode(root, needle, exact = false)
            ?: return false

        var clickable: AccessibilityNodeInfo? = exact
        while (clickable != null && !clickable.isClickable) {
            clickable = clickable.parent
        }
        return if (clickable != null) {
            clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } else {
            exact.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    private fun findMatchingNode(
        node: AccessibilityNodeInfo?,
        needle: String,
        exact: Boolean
    ): AccessibilityNodeInfo? {
        if (node == null) return null
        val t = node.text?.toString()?.trim()?.lowercase().orEmpty()
        val d = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
        val matches = if (exact) {
            t == needle || d == needle
        } else {
            (t.isNotEmpty() && t.contains(needle)) || (d.isNotEmpty() && d.contains(needle))
        }
        if (matches) return node
        for (i in 0 until node.childCount) {
            val found = findMatchingNode(node.getChild(i), needle, exact)
            if (found != null) return found
        }
        return null
    }

    fun typeTextIntoFocusedOrSearch(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findEditableNode(root)
            ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val found = findEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    fun scrollScreen(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val scrollable = findScrollableNode(root) ?: return false
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        return scrollable.performAction(action)
    }

    suspend fun toggleQuickSetting(vararg tileNames: String): Boolean {
        if (!performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)) return false
        kotlinx.coroutines.delay(500)
        var clicked = false
        for (name in tileNames) {
            if (clickNodeByText(name)) {
                clicked = true
                break
            }
        }
        kotlinx.coroutines.delay(350)
        performGlobalAction(GLOBAL_ACTION_BACK)
        return clicked
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val found = findScrollableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }
}
