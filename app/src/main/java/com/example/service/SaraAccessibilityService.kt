package com.example.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Optional user-enabled Accessibility helper for:
 * 1) Completing a single time-boxed WhatsApp send action after user request.
 * 2) Reading visible on-screen text when Screen Share vision capture isn't active.
 */
class SaraAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        isRunning = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg != WHATSAPP_PKG && pkg != WHATSAPP_BIZ_PKG) return

        val pending = pendingAutoSendText ?: return
        if (System.currentTimeMillis() > pendingAutoSendExpiresAt) {
            pendingAutoSendText = null
            return
        }

        val root = rootInActiveWindow ?: return
        if (!composerMatchesPendingText(root, pending)) return
        if (tryClickSendButton(root)) {
            pendingAutoSendText = null
            pendingAutoSendExpiresAt = 0L
        }
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
            isRunning = false
        }
    }

    private fun composerMatchesPendingText(root: AccessibilityNodeInfo, expected: String): Boolean {
        val needle = expected.trim()
        if (needle.isBlank()) return false
        val entryIds = listOf(
            "com.whatsapp:id/entry",
            "com.whatsapp.w4b:id/entry"
        )
        for (id in entryIds) {
            val nodes = root.findAccessibilityNodeInfosByViewId(id)
            val match = nodes?.any { node ->
                val text = node.text?.toString()?.trim().orEmpty()
                text.equals(needle, ignoreCase = true) ||
                    (needle.length >= 4 && text.contains(needle, ignoreCase = true))
            } == true
            if (match) return true
        }
        return false
    }

    private fun tryClickSendButton(root: AccessibilityNodeInfo): Boolean {
        val sendIds = listOf(
            "com.whatsapp:id/send",
            "com.whatsapp.w4b:id/send"
        )
        for (id in sendIds) {
            val nodes = root.findAccessibilityNodeInfosByViewId(id)
            val clickable = nodes?.firstOrNull { it.isVisibleToUser && it.isClickable }
            if (clickable != null) {
                return clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        }
        val byText = root.findAccessibilityNodeInfosByText("Send")
        val target = byText?.firstOrNull {
            it.isVisibleToUser && it.isClickable &&
                (it.contentDescription?.toString()?.equals("Send", ignoreCase = true) == true)
        }
        return target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
    }

    private fun collectVisibleText(node: AccessibilityNodeInfo?, builder: StringBuilder, limit: Int) {
        if (node == null || builder.length >= limit) return
        val text = node.text?.toString()?.trim()
        if (!text.isNullOrBlank()) {
            builder.append(text).append('\n')
        }
        for (i in 0 until node.childCount) {
            if (builder.length >= limit) break
            collectVisibleText(node.getChild(i), builder, limit)
        }
    }

    companion object {
        private const val WHATSAPP_PKG = "com.whatsapp"
        private const val WHATSAPP_BIZ_PKG = "com.whatsapp.w4b"
        private const val AUTO_SEND_WINDOW_MS = 10_000L

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var instance: SaraAccessibilityService? = null

        @Volatile
        private var pendingAutoSendText: String? = null

        @Volatile
        private var pendingAutoSendExpiresAt: Long = 0L

        fun armAutoSendForNextWhatsApp(message: String) {
            pendingAutoSendText = message.trim()
            pendingAutoSendExpiresAt = System.currentTimeMillis() + AUTO_SEND_WINDOW_MS
        }

        fun clearAutoSend() {
            pendingAutoSendText = null
            pendingAutoSendExpiresAt = 0L
        }

        fun getCurrentScreenText(maxChars: Int = 2500): String? {
            val root = instance?.rootInActiveWindow ?: return null
            val sb = StringBuilder()
            instance?.collectVisibleText(root, sb, maxChars)
            return sb.toString().trim().takeIf { it.isNotBlank() }
        }
    }
}
