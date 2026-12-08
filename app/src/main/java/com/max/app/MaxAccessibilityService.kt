package com.max.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class MaxAccessibilityService : AccessibilityService() {

    enum class PendingAction {
        WHATSAPP_SEND,
        WHATSAPP_CALL,
        WHATSAPP_VIDEO_CALL,
        EMAIL_SEND
    }

    companion object {
        @Volatile
        private var currentAction: PendingAction? = null

        @Volatile
        private var armedAtMs: Long = 0L

        fun armAction(action: PendingAction) {
            currentAction = action
            armedAtMs = System.currentTimeMillis()
        }

        fun clearAction() {
            currentAction = null
            armedAtMs = 0L
        }

        fun getActiveAction(maxAgeMs: Long = 20000L): PendingAction? {
            val act = currentAction ?: return null
            if (System.currentTimeMillis() - armedAtMs > maxAgeMs) {
                currentAction = null
                armedAtMs = 0L
                return null
            }
            return act
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var isProcessing = false

    override fun onServiceConnected() {
        super.onServiceConnected()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val action = getActiveAction() ?: return
        if (isProcessing) return

        val root = rootInActiveWindow ?: return
        isProcessing = true

        handler.postDelayed({
            try {
                when (action) {
                    PendingAction.WHATSAPP_SEND -> {
                        if (clickByKeywords(root, listOf("enviar", "send"))) {
                            clearAction()
                        }
                    }
                    PendingAction.WHATSAPP_VIDEO_CALL -> {
                        if (clickByKeywords(root, listOf("chamada de vídeo", "video call", "vídeo"))) {
                            clearAction()
                        }
                    }
                    PendingAction.WHATSAPP_CALL -> {
                        if (clickByKeywords(root, listOf("chamada de voz", "voice call", "ligar", "chamada"))) {
                            clearAction()
                        }
                    }
                    PendingAction.EMAIL_SEND -> {
                        if (clickByKeywords(root, listOf("enviar", "send"))) {
                            clearAction()
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                root.recycle()
                isProcessing = false
            }
        }, 700L)
    }

    private fun clickByKeywords(root: AccessibilityNodeInfo, keywords: List<String>): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val text = node.text?.toString()?.lowercase().orEmpty()
            val matches = keywords.any { kw -> desc.contains(kw) || text.contains(kw) }

            if (matches) {
                if (node.isClickable) {
                    val clicked = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    if (clicked) return true
                }
                var parent = node.parent
                while (parent != null) {
                    if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true
                    }
                    parent = parent.parent
                }
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                if (!bounds.isEmpty) {
                    tapAt(bounds.centerX().toFloat(), bounds.centerY().toFloat())
                    return true
                }
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return false
    }

    private fun tapAt(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 80L))
            .build()
        dispatchGesture(gesture, null, null)
    }

    override fun onInterrupt() {
        clearAction()
    }

    override fun onDestroy() {
        clearAction()
        super.onDestroy()
    }
}
