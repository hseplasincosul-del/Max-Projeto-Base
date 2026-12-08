package com.max.app

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.text.Normalizer
import java.util.Locale

class MaxAccessibilityService : AccessibilityService() {

    companion object {
        enum class PendingAction {
            NONE,
            WHATSAPP_SEND,
            EMAIL_SEND,
            WHATSAPP_CALL,
            WHATSAPP_VIDEO_CALL
        }

        @Volatile
        var pendingAction: PendingAction = PendingAction.NONE

        @Volatile
        var pendingExpiresAtMs: Long = 0L

        fun armAction(action: PendingAction, ttlMs: Long = 12000L) {
            pendingAction = action
            pendingExpiresAtMs = System.currentTimeMillis() + ttlMs
        }

        fun clearAction() {
            pendingAction = PendingAction.NONE
            pendingExpiresAtMs = 0L
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var isExecutingClick = false

    private fun normalize(text: String?): String {
        if (text.isNullOrBlank()) return ""
        val noAccents = Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        return noAccents.lowercase(Locale("pt", "BR")).trim()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val action = pendingAction
        if (action == PendingAction.NONE) return

        if (System.currentTimeMillis() > pendingExpiresAtMs) {
            clearAction()
            return
        }

        if (isExecutingClick) return

        val eventType = event?.eventType ?: return
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_VIEW_FOCUSED
        ) {
            return
        }

        isExecutingClick = true
        handler.postDelayed({
            try {
                attemptClickForPendingAction()
            } finally {
                isExecutingClick = false
            }
        }, 450L)
    }

    private fun attemptClickForPendingAction() {
        val action = pendingAction
        if (action == PendingAction.NONE || System.currentTimeMillis() > pendingExpiresAtMs) {
            clearAction()
            return
        }

        val root = rootInActiveWindow ?: return
        val clicked = when (action) {
            PendingAction.WHATSAPP_SEND -> clickWhatsAppSendButton(root)
            PendingAction.EMAIL_SEND -> clickEmailSendButton(root)
            PendingAction.WHATSAPP_CALL -> clickWhatsAppCallButton(root, video = false)
            PendingAction.WHATSAPP_VIDEO_CALL -> clickWhatsAppCallButton(root, video = true)
            PendingAction.NONE -> false
        }

        if (clicked) {
            clearAction()
        }
    }

    private fun clickWhatsAppSendButton(root: AccessibilityNodeInfo): Boolean {
        val targetLabels = listOf("enviar", "send", "enviar mensagem", "send message")
        val found = findClickableNodeByLabels(root, targetLabels)
        if (found != null && performClickOnNode(found)) {
            return true
        }

        val editBox = findFirstEditText(root)
        if (editBox != null) {
            val parent = editBox.parent
            if (parent != null) {
                val siblingButton = findClickableButtonAfter(parent, editBox)
                if (siblingButton != null && performClickOnNode(siblingButton)) {
                    return true
                }
            }
        }
        return false
    }

    private fun clickEmailSendButton(root: AccessibilityNodeInfo): Boolean {
        val targetLabels = listOf("enviar", "send", "enviar e-mail", "enviar email", "send email")
        val found = findClickableNodeByLabels(root, targetLabels)
        return found != null && performClickOnNode(found)
    }

    private fun clickWhatsAppCallButton(root: AccessibilityNodeInfo, video: Boolean): Boolean {
        val targetLabels = if (video) {
            listOf("chamada de video", "chamada de vídeo", "ligacao de video", "video call", "video")
        } else {
            listOf("chamada de voz", "ligacao", "ligar", "voice call", "call", "chamada")
        }
        val found = findClickableNodeByLabels(root, targetLabels)
        return found != null && performClickOnNode(found)
    }

    private fun findClickableNodeByLabels(
        root: AccessibilityNodeInfo,
        labels: List<String>
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val textNorm = normalize(node.text?.toString())
            val descNorm = normalize(node.contentDescription?.toString())

            val matches = labels.any { label ->
                textNorm == label || descNorm == label ||
                    (textNorm.isNotEmpty() && textNorm.contains(label)) ||
                    (descNorm.isNotEmpty() && descNorm.contains(label))
            }

            if (matches) {
                val clickable = ascendToClickable(node)
                if (clickable != null) return clickable
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun ascendToClickable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable && current.isEnabled) {
                return current
            }
            current = current.parent
            depth++
        }
        return null
    }

    private fun findFirstEditText(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isEditable) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun findClickableButtonAfter(
        container: AccessibilityNodeInfo,
        anchor: AccessibilityNodeInfo
    ): AccessibilityNodeInfo? {
        var passedAnchor = false
        for (i in 0 until container.childCount) {
            val child = container.getChild(i) ?: continue
            if (child == anchor) {
                passedAnchor = true
                continue
            }
            if (passedAnchor) {
                val clickable = ascendToClickable(child)
                if (clickable != null) return clickable
            }
        }
        return null
    }

    private fun performClickOnNode(node: AccessibilityNodeInfo): Boolean {
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: Exception) {
            false
        }
    }

    override fun onInterrupt() {}
}
