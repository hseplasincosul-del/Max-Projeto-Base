package com.max.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

class MaxAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var clickAttempts = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        isRunning = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!MainActivity.autoSendWhatsAppPending) return

        val pkg = event?.packageName?.toString().orEmpty()
        if (pkg.isNotEmpty() && pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") {
            return
        }

        tryClickWhatsAppSendButton()
    }

    private fun tryClickWhatsAppSendButton(): Boolean {
        if (!MainActivity.autoSendWhatsAppPending) return false

        val root = rootInActiveWindow ?: return false
        val targetNode = findSendButtonNode(root)
        if (targetNode != null) {
            val clicked = performClickOnNode(targetNode)
            if (clicked) {
                MainActivity.autoSendWhatsAppPending = false
                clickAttempts = 0
                return true
            }
        }

        clickAttempts++
        if (clickAttempts <= 8) {
            handler.postDelayed({
                if (MainActivity.autoSendWhatsAppPending) {
                    tryClickWhatsAppSendButton()
                }
            }, 350L)
        } else {
            MainActivity.autoSendWhatsAppPending = false
            clickAttempts = 0
        }
        return false
    }

    private fun findSendButtonNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val knownIds = listOf(
            "com.whatsapp:id/send",
            "com.whatsapp:id/send_btn",
            "com.whatsapp.w4b:id/send",
            "com.whatsapp.w4b:id/send_btn"
        )
        for (id in knownIds) {
            val found = root.findAccessibilityNodeInfosByViewId(id)
            val clickable = found?.firstOrNull { it.isEnabled && (it.isClickable || it.parent?.isClickable == true) }
            if (clickable != null) {
                return if (clickable.isClickable) clickable else clickable.parent
            }
        }

        return traverseForSendNode(root)
    }

    private fun traverseForSendNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val desc = node.contentDescription?.toString()?.lowercase(Locale("pt", "BR")).orEmpty()
        val text = node.text?.toString()?.lowercase(Locale("pt", "BR")).orEmpty()
        val isSendLabel = desc == "enviar" ||
            desc == "send" ||
            desc.contains("enviar mensagem") ||
            text == "enviar" ||
            text == "send"

        if (isSendLabel && node.isEnabled) {
            if (node.isClickable) return node
            var parent = node.parent
            var depth = 0
            while (parent != null && depth < 3) {
                if (parent.isClickable && parent.isEnabled) return parent
                parent = parent.parent
                depth++
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = traverseForSendNode(child)
            if (match != null) return match
        }
        return null
    }

    private fun performClickOnNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        var parent = node.parent
        var depth = 0
        while (parent != null && depth < 3) {
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            parent = parent.parent
            depth++
        }
        return false
    }

    override fun onInterrupt() {
        MainActivity.autoSendWhatsAppPending = false
        clickAttempts = 0
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isRunning = false
        MainActivity.autoSendWhatsAppPending = false
        clickAttempts = 0
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isRunning = false
        MainActivity.autoSendWhatsAppPending = false
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        @Volatile
        var isRunning: Boolean = false

        fun triggerAutoSendNow(service: AccessibilityService?): Boolean {
            val maxAcc = service as? MaxAccessibilityService ?: return false
            maxAcc.clickAttempts = 0
            return maxAcc.tryClickWhatsAppSendButton()
        }
    }
}
