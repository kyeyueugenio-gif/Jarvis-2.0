package com.kyeyune.jarvis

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
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume

class AssistantAccessibilityService : AccessibilityService() {

    companion object {
        var instance: AssistantAccessibilityService? = null
            private set
    }

    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        instance = null
    }

    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun openNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun openQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

    fun takeScreenshotAction(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        } else false

    /** Captures current screen as a compressed Base64 JPEG for May's Screen Vision */
    suspend fun captureScreenBase64(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hwBuffer = screenshot.hardwareBuffer
                            val colorSpace = screenshot.colorSpace
                            val bmp = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                            val softBmp = bmp?.copy(Bitmap.Config.ARGB_8888, false)
                            hwBuffer.close()
                            if (softBmp != null) {
                                val scaled = Bitmap.createScaledBitmap(
                                    softBmp,
                                    (softBmp.width * 0.5f).toInt(),
                                    (softBmp.height * 0.5f).toInt(),
                                    true
                                )
                                val baos = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.JPEG, 70, baos)
                                cont.resume(Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP))
                            } else {
                                cont.resume(null)
                            }
                        } catch (e: Exception) {
                            cont.resume(null)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        cont.resume(null)
                    }
                }
            )
        }
    }

    fun performSwipeGesture(scrollDown: Boolean): Boolean {
        val dm = resources.displayMetrics
        val centerX = dm.widthPixels / 2f
        val startY = if (scrollDown) dm.heightPixels * 0.78f else dm.heightPixels * 0.25f
        val endY = if (scrollDown) dm.heightPixels * 0.22f else dm.heightPixels * 0.78f

        val path = Path().apply {
            moveTo(centerX, startY)
            lineTo(centerX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 280L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun scrollScreen(forward: Boolean): Boolean = performSwipeGesture(scrollDown = forward)

    fun clickNodeByText(targetText: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val cleanTarget = targetText.trim()
        if (cleanTarget.isBlank()) return false

        val exactMatches = root.findAccessibilityNodeInfosByText(cleanTarget)
        for (node in exactMatches) {
            if (clickNodeOrParent(node)) return true
        }

        val keywords = cleanTarget.lowercase().split(" ").filter { it.length > 2 }
        if (keywords.isNotEmpty()) {
            val allNodes = mutableListOf<AccessibilityNodeInfo>()
            collectAllNodes(root, allNodes)
            val bestNode = allNodes.firstOrNull { node ->
                val combined = "${node.text ?: ""} ${node.contentDescription ?: ""}".lowercase()
                combined.isNotBlank() && keywords.all { combined.contains(it) }
            } ?: allNodes.firstOrNull { node ->
                val combined = "${node.text ?: ""} ${node.contentDescription ?: ""}".lowercase()
                combined.isNotBlank() && keywords.any { combined.contains(it) }
            }
            if (bestNode != null && clickNodeOrParent(bestNode)) return true
        }
        return false
    }

    fun clickItemByPosition(oneBasedIndex: Int): Boolean {
        val root = rootInActiveWindow ?: return false
        val allNodes = mutableListOf<AccessibilityNodeInfo>()
        collectAllNodes(root, allNodes)

        val candidates = allNodes.filter { node ->
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val desc = "${node.text ?: ""} ${node.contentDescription ?: ""}".trim()
            node.isClickable && rect.height() > 220 && rect.width() > 300 && desc.length > 10
        }

        val chosen = candidates.getOrNull((oneBasedIndex - 1).coerceAtLeast(0)) ?: return false
        return chosen.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** Finds and clicks the first visible input/search box and types text into it */
    fun findAndTypeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }

        val allNodes = mutableListOf<AccessibilityNodeInfo>()
        collectAllNodes(root, allNodes)
        val editNode = allNodes.firstOrNull { it.isEditable } ?: return false
        editNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun collectAllNodes(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        out.add(node)
        for (i in 0 until node.childCount) {
            collectAllNodes(node.getChild(i), out)
        }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var current = node
        while (current != null) {
            if (current.isClickable) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        val rect = Rect()
        node?.getBoundsInScreen(rect)
        if (!rect.isEmpty) {
            val path = Path().apply {
                moveTo(rect.exactCenterX(), rect.exactCenterY())
                lineTo(rect.exactCenterX(), rect.exactCenterY() + 1f)
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 50L, 60L))
                .build()
            return dispatchGesture(gesture, null, null)
        }
        return false
    }

    fun dumpVisibleText(maxChars: Int = 900): String {
        val root = rootInActiveWindow ?: return "No active screen content."
        val sb = StringBuilder()
        collectText(root, sb, maxChars)
        return sb.toString().ifBlank { "Screen has no readable text." }
    }

    private fun collectText(node: AccessibilityNodeInfo?, sb: StringBuilder, maxChars: Int) {
        if (node == null || sb.length >= maxChars) return
        val label = node.text ?: node.contentDescription
        if (!label.isNullOrBlank()) {
            sb.append(label.toString().trim()).append(" | ")
        }
        for (i in 0 until node.childCount) {
            collectText(node.getChild(i), sb, maxChars)
        }
    }
}
