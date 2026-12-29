package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.actions.OrionSafety
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * User-enabled Accessibility helper combining Sara's WhatsApp auto-send with Orion's:
 * 1) Zero-popup Android 11+ (API 30+) takeScreenshot() for real-time Vision.
 * 2) Safe screen reading (skipping password fields, redacting OTPs, blocking banking apps).
 * 3) Screen control actions: tap, type, scroll, back, home.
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
        if (node.isPassword) return
        val text = node.text?.toString()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: node.contentDescription?.toString()?.trim()
        if (!text.isNullOrBlank()) {
            builder.append(text).append('\n')
        }
        for (i in 0 until node.childCount) {
            if (builder.length >= limit) break
            collectVisibleText(node.getChild(i), builder, limit)
        }
    }

    private fun findBestClickableNode(
        node: AccessibilityNodeInfo?,
        queryLower: String
    ): AccessibilityNodeInfo? {
        if (node == null || node.isPassword) return null
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val matches = (text.isNotBlank() && text.lowercase().contains(queryLower)) ||
            (desc.isNotBlank() && desc.lowercase().contains(queryLower))
        if (matches && node.isVisibleToUser) {
            var cur: AccessibilityNodeInfo? = node
            while (cur != null) {
                if (cur.isClickable) return cur
                cur = cur.parent
            }
            return node
        }
        for (i in 0 until node.childCount) {
            val found = findBestClickableNode(node.getChild(i), queryLower)
            if (found != null) return found
        }
        return null
    }

    private fun findEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null || node.isPassword) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val found = findEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isScrollable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val found = findScrollableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun isForegroundBlocked(): Boolean {
        val pkg = rootInActiveWindow?.packageName?.toString().orEmpty()
        if (pkg.isBlank()) return false
        val label = runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
        return OrionSafety.isBlockedApp(label, pkg)
    }

    private fun captureScreenshotInternal(onResult: (String?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onResult(null)
            return
        }
        if (isForegroundBlocked()) {
            onResult(null)
            return
        }
        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val b64 = runCatching {
                            val hwBitmap = Bitmap.wrapHardwareBuffer(
                                result.hardwareBuffer,
                                result.colorSpace
                            )
                            val swBitmap = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                            hwBitmap?.recycle()
                            if (swBitmap == null) return@runCatching null
                            val maxDim = max(swBitmap.width, swBitmap.height).coerceAtLeast(1)
                            val scale = (720f / maxDim.toFloat()).coerceAtMost(1f)
                            val scaled = if (scale < 1f) {
                                Bitmap.createScaledBitmap(
                                    swBitmap,
                                    (swBitmap.width * scale).toInt().coerceAtLeast(1),
                                    (swBitmap.height * scale).toInt().coerceAtLeast(1),
                                    true
                                ).also { swBitmap.recycle() }
                            } else {
                                swBitmap
                            }
                            val baos = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 65, baos)
                            scaled.recycle()
                            Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                        }.getOrNull()
                        runCatching { result.hardwareBuffer.close() }
                        onResult(b64)
                    }

                    override fun onFailure(errorCode: Int) {
                        onResult(null)
                    }
                }
            )
        }.onFailure {
            onResult(null)
        }
    }

    private fun tapByCenterGesture(node: AccessibilityNodeInfo): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty) return false
        val cx = rect.exactCenterX()
        val cy = rect.exactCenterY()
        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        return dispatchGesture(
            GestureDescription.Builder().addStroke(stroke).build(),
            null,
            null
        )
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

        fun currentPackage(): String? = instance?.rootInActiveWindow?.packageName?.toString()

        fun isCurrentAppBlocked(): Boolean = instance?.isForegroundBlocked() == true

        /**
         * Reads visible screen text while skipping password inputs, blocking sensitive apps,
         * and masking OTP / 4-8 digit numeric codes.
         */
        fun getCurrentScreenText(maxChars: Int = 2500): String? {
            val svc = instance ?: return null
            if (svc.isForegroundBlocked()) {
                return "[Protected financial or password app — screen content hidden for safety]"
            }
            val root = svc.rootInActiveWindow ?: return null
            val sb = StringBuilder()
            svc.collectVisibleText(root, sb, maxChars)
            val raw = sb.toString().trim().takeIf { it.isNotBlank() } ?: return null
            return OrionSafety.redactSensitiveCodes(raw)
        }

        /**
         * Zero-popup Android 11+ (API 30+) screenshot capture scaled to 720px JPEG Base64.
         * Invokes onResult(null) on older OS versions, protected apps, or disabled service.
         */
        fun takeScreenshotBase64(onResult: (String?) -> Unit) {
            val svc = instance
            if (svc == null) {
                onResult(null)
                return
            }
            svc.captureScreenshotInternal(onResult)
        }

        fun tapByLabel(query: String): Pair<Boolean, String> {
            val svc = instance ?: return false to "Accessibility service is not enabled"
            if (svc.isForegroundBlocked()) {
                return false to "Blocked for safety in banking, wallet, or password apps"
            }
            val cleaned = query.trim()
            if (cleaned.isBlank()) return false to "Missing button label"
            if (OrionSafety.isRiskyButton(cleaned)) {
                return false to "Refused risky tap '$cleaned' — please tap it yourself to confirm"
            }
            val root = svc.rootInActiveWindow ?: return false to "No active window"
            val target = svc.findBestClickableNode(root, cleaned.lowercase())
                ?: return false to "Could not find '$cleaned' on screen"
            val labelText = (target.text?.toString() ?: target.contentDescription?.toString()).orEmpty()
            if (OrionSafety.isRiskyButton(labelText)) {
                return false to "Refused risky tap '$labelText' — please tap it yourself to confirm"
            }
            val clicked = if (target.isClickable) {
                target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } else {
                svc.tapByCenterGesture(target)
            }
            return if (clicked) true to "Tapped '$cleaned'" else false to "Tap failed for '$cleaned'"
        }

        fun typeText(text: String): Pair<Boolean, String> {
            val svc = instance ?: return false to "Accessibility service is not enabled"
            if (svc.isForegroundBlocked()) {
                return false to "Blocked for safety in banking, wallet, or password apps"
            }
            val root = svc.rootInActiveWindow ?: return false to "No active window"
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?.takeIf { !it.isPassword && it.isEditable }
                ?: svc.findEditableNode(root)
                ?: return false to "No editable text field found on screen"
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            return if (ok) true to "Typed text" else false to "Could not enter text into field"
        }

        fun performScroll(down: Boolean): Pair<Boolean, String> {
            val svc = instance ?: return false to "Accessibility service is not enabled"
            if (svc.isForegroundBlocked()) {
                return false to "Blocked for safety in banking, wallet, or password apps"
            }
            val root = svc.rootInActiveWindow ?: return false to "No active window"
            val scrollable = svc.findScrollableNode(root)
                ?: return false to "No scrollable area on screen"
            val action = if (down) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
            val ok = scrollable.performAction(action)
            return if (ok) {
                true to if (down) "Scrolled down" else "Scrolled up"
            } else {
                false to "Could not scroll further"
            }
        }

        fun goBack(): Pair<Boolean, String> {
            val svc = instance ?: return false to "Accessibility service is not enabled"
            return if (svc.performGlobalAction(GLOBAL_ACTION_BACK)) {
                true to "Went back"
            } else {
                false to "Could not navigate back"
            }
        }

        fun goHome(): Pair<Boolean, String> {
            val svc = instance ?: return false to "Accessibility service is not enabled"
            return if (svc.performGlobalAction(GLOBAL_ACTION_HOME)) {
                true to "Returned home"
            } else {
                false to "Could not return home"
            }
        }
    }
}

