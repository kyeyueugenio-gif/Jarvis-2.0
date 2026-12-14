package com.kyeyune.jarvis

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AssistantAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AssistantAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (instance == null) instance = this
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    fun performHome(): Boolean = try {
        performGlobalAction(GLOBAL_ACTION_HOME)
    } catch (_: Exception) {
        false
    }

    fun performBack(): Boolean = try {
        performGlobalAction(GLOBAL_ACTION_BACK)
    } catch (_: Exception) {
        false
    }

    fun dumpVisibleText(): String {
        return try {
            val root = rootInActiveWindow ?: return ""
            val lines = LinkedHashSet<String>()
            collectTextNodes(root, lines, 0)
            lines.take(80).joinToString("\n")
        } catch (_: Exception) {
            ""
        }
    }

    private fun collectTextNodes(node: AccessibilityNodeInfo?, out: MutableSet<String>, depth: Int) {
        if (node == null || depth > 25) return
        try {
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (text.isNotBlank()) out.add(text)
            if (desc.isNotBlank() && desc != text) out.add(desc)

            for (i in 0 until node.childCount) {
                collectTextNodes(node.getChild(i), out, depth + 1)
            }
        } catch (_: Exception) {
        }
    }

    fun clickNodeByText(query: String): Boolean {
        return try {
            val root = rootInActiveWindow ?: return false
            val targetNode = findNodeMatching(root, query.trim().lowercase(), 0) ?: return false

            var current: AccessibilityNodeInfo? = targetNode
            while (current != null) {
                if (current.isClickable) {
                    return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                current = current.parent
            }
            targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: Exception) {
            false
        }
    }

    private fun findNodeMatching(node: AccessibilityNodeInfo?, query: String, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 25) return null
        try {
            val text = node.text?.toString()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            if (text.contains(query) || desc.contains(query)) {
                return node
            }
            for (i in 0 until node.childCount) {
                val found = findNodeMatching(node.getChild(i), query, depth + 1)
                if (found != null) return found
            }
        } catch (_: Exception) {
        }
        return null
    }

    fun typeText(textToType: String, hintQuery: String = ""): Boolean {
        return try {
            val root = rootInActiveWindow ?: return false
            val target = if (hintQuery.isNotBlank()) {
                findEditableNode(root, hintQuery.trim().lowercase(), 0) ?: findFirstEditable(root, 0)
            } else {
                findFirstEditable(root, 0)
            } ?: return false

            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, textToType)
            }
            target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (_: Exception) {
            false
        }
    }

    private fun findEditableNode(node: AccessibilityNodeInfo?, query: String, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 25) return null
        try {
            val text = node.text?.toString()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            if (node.isEditable && (text.contains(query) || desc.contains(query))) return node
            for (i in 0 until node.childCount) {
                val found = findEditableNode(node.getChild(i), query, depth + 1)
                if (found != null) return found
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 25) return null
        try {
            if (node.isEditable) return node
            for (i in 0 until node.childCount) {
                val found = findFirstEditable(node.getChild(i), depth + 1)
                if (found != null) return found
            }
        } catch (_: Exception) {
        }
        return null
    }

    fun scrollScreen(forward: Boolean): Boolean {
        // 1. Try standard semantic node scroll first
        try {
            val root = rootInActiveWindow
            val scrollable = findScrollableNode(root, 0)
            if (scrollable != null) {
                val action = if (forward) {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                }
                if (scrollable.performAction(action)) return true
            }
        } catch (_: Exception) {
        }

        // 2. Fallback to real finger swipe gesture (works in YouTube, Chrome, Compose, etc.)
        return performSwipeGesture(scrollDown = forward)
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 25) return null
        try {
            if (node.isScrollable) return node
            for (i in 0 until node.childCount) {
                val found = findScrollableNode(node.getChild(i), depth + 1)
                if (found != null) return found
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun performSwipeGesture(scrollDown: Boolean): Boolean {
        return try {
            val dm = resources.displayMetrics
            val x = dm.widthPixels / 2f
            val startY = if (scrollDown) dm.heightPixels * 0.72f else dm.heightPixels * 0.28f
            val endY = if (scrollDown) dm.heightPixels * 0.28f else dm.heightPixels * 0.72f

            val path = Path().apply {
                moveTo(x, startY)
                lineTo(x, endY)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 280L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        } catch (_: Exception) {
            false
        }
    }

    fun captureScreenBase64(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        var encoded: String? = null
        val latch = CountDownLatch(1)

        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hwBitmap = Bitmap.wrapHardwareBuffer(
                                screenshot.hardwareBuffer,
                                screenshot.colorSpace
                            )
                            val softBitmap = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                            screenshot.hardwareBuffer.close()
                            if (softBitmap != null) {
                                val out = ByteArrayOutputStream()
                                softBitmap.compress(Bitmap.CompressFormat.JPEG, 60, out)
                                encoded = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                                softBitmap.recycle()
                            }
                            hwBitmap?.recycle()
                        } catch (_: Exception) {
                        } finally {
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                }
            )
            latch.await(3, TimeUnit.SECONDS)
        } catch (_: Exception) {
        }
        return encoded
    }
}
