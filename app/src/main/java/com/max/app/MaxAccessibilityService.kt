package com.max.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

class MaxAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var waAttempts = 0
    private var emailAttempts = 0
    private var spotifyAttempts = 0
    private var waCallAttempts = 0
    private var waCallVideoMode = false

    private lateinit var waRunnable: Runnable
    private lateinit var emailRunnable: Runnable
    private lateinit var spotifyRunnable: Runnable
    private lateinit var waCallRunnable: Runnable

    override fun onCreate() {
        super.onCreate()

        waRunnable = Runnable {
            if (!MainActivity.autoSendWhatsAppPending) return@Runnable
            val clicked = tryClickWhatsAppSendWhenReady()
            if (clicked) {
                MainActivity.autoSendWhatsAppPending = false
                waAttempts = 0
                return@Runnable
            }
            waAttempts++
            if (waAttempts <= 20) {
                handler.postDelayed(waRunnable, 450L)
            } else {
                MainActivity.autoSendWhatsAppPending = false
                waAttempts = 0
            }
        }

        emailRunnable = Runnable {
            if (!MainActivity.autoSendEmailPending) return@Runnable
            val clicked = tryClickSendButton(isEmail = true)
            if (clicked) {
                MainActivity.autoSendEmailPending = false
                emailAttempts = 0
                return@Runnable
            }
            emailAttempts++
            if (emailAttempts <= 15) {
                handler.postDelayed(emailRunnable, 450L)
            } else {
                MainActivity.autoSendEmailPending = false
                emailAttempts = 0
            }
        }

        spotifyRunnable = Runnable {
            if (!MainActivity.autoPlaySpotifyPending) return@Runnable
            val clicked = tryClickSpotifyPlayOnce()
            if (clicked) {
                MainActivity.autoPlaySpotifyPending = false
                spotifyAttempts = 0
                return@Runnable
            }
            spotifyAttempts++
            if (spotifyAttempts <= 5) {
                handler.postDelayed(spotifyRunnable, 700L)
            } else {
                MainActivity.autoPlaySpotifyPending = false
                spotifyAttempts = 0
            }
        }

        waCallRunnable = Runnable {
            if (!MainActivity.autoWhatsAppCallPending) return@Runnable
            val clicked = tryClickWhatsAppCallButton(waCallVideoMode)
            if (clicked) {
                MainActivity.autoWhatsAppCallPending = false
                waCallAttempts = 0
                return@Runnable
            }
            waCallAttempts++
            if (waCallAttempts <= 12) {
                handler.postDelayed(waCallRunnable, 500L)
            } else {
                MainActivity.autoWhatsAppCallPending = false
                waCallAttempts = 0
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isRunning = true
        instance = this
        if (MainActivity.autoSendWhatsAppPending) {
            scheduleWhatsAppClick(450L)
        }
        if (MainActivity.autoPlaySpotifyPending) {
            scheduleSpotifyPlayClick(1200L)
        }
        if (MainActivity.autoWhatsAppCallPending) {
            scheduleWhatsAppCallClick(waCallVideoMode, 700L)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString().orEmpty()

        if (MainActivity.autoSendWhatsAppPending && (pkg.isEmpty() || pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b")) {
            scheduleWhatsAppClick(200L)
        }

        if (MainActivity.autoSendEmailPending && (pkg.isEmpty() || pkg == "com.google.android.gm")) {
            scheduleEmailClick(250L)
        }

        if (MainActivity.autoPlaySpotifyPending && (pkg.isEmpty() || pkg == "com.spotify.music")) {
            scheduleSpotifyPlayClick(600L)
        }

        if (MainActivity.autoWhatsAppCallPending && (pkg.isEmpty() || pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b")) {
            scheduleWhatsAppCallClick(waCallVideoMode, 250L)
        }
    }

    fun scheduleWhatsAppClick(delayMs: Long) {
        if (!::waRunnable.isInitialized) return
        handler.removeCallbacks(waRunnable)
        handler.postDelayed(waRunnable, delayMs)
    }

    fun scheduleSpotifyPlayClick(delayMs: Long) {
        if (!::spotifyRunnable.isInitialized || !MainActivity.autoPlaySpotifyPending) return
        handler.removeCallbacks(spotifyRunnable)
        handler.postDelayed(spotifyRunnable, delayMs)
    }

    fun scheduleWhatsAppCallClick(isVideo: Boolean, delayMs: Long) {
        if (!::waCallRunnable.isInitialized) return
        waCallVideoMode = isVideo
        handler.removeCallbacks(waCallRunnable)
        handler.postDelayed(waCallRunnable, delayMs)
    }

    private fun scheduleEmailClick(delayMs: Long) {
        if (!::emailRunnable.isInitialized) return
        handler.removeCallbacks(emailRunnable)
        handler.postDelayed(emailRunnable, delayMs)
    }

    private fun tryClickWhatsAppSendWhenReady(): Boolean {
        val root = rootInActiveWindow ?: return false
        if (!hasNonEmptyWhatsAppInput(root)) return false
        val targetNode = findSendButtonNode(root, isEmail = false) ?: return false
        return performClickOnNode(targetNode)
    }

    private fun hasNonEmptyWhatsAppInput(root: AccessibilityNodeInfo): Boolean {
        val editNodes = mutableListOf<AccessibilityNodeInfo>()
        collectEditTexts(root, editNodes)
        for (edit in editNodes) {
            val txt = edit.text?.toString().orEmpty().trim()
            val hint = edit.hintText?.toString()?.lowercase(Locale("pt", "BR")).orEmpty()
            val isMsgField = hint.contains("mensagem") || hint.contains("message") || editNodes.size == 1
            if (isMsgField && txt.isNotEmpty() && !txt.equals(hint, ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    private fun collectEditTexts(node: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        val cls = node.className?.toString().orEmpty()
        if (cls.contains("EditText")) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectEditTexts(child, out)
        }
    }

    private fun tryClickSendButton(isEmail: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val targetNode = findSendButtonNode(root, isEmail) ?: return false
        return performClickOnNode(targetNode)
    }

    private fun tryClickSpotifyPlayOnce(): Boolean {
        val root = rootInActiveWindow ?: return false
        val playNode = traverseForPlayNode(root) ?: return false
        return performClickOnNode(playNode)
    }

    private fun tryClickWhatsAppCallButton(isVideo: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val callNode = traverseForWhatsAppCallNode(root, isVideo) ?: return false
        return performClickOnNode(callNode)
    }

    private fun findSendButtonNode(root: AccessibilityNodeInfo, isEmail: Boolean): AccessibilityNodeInfo? {
        val knownIds = if (isEmail) {
            listOf(
                "com.google.android.gm:id/send",
                "com.google.android.gm:id/action_send"
            )
        } else {
            listOf(
                "com.whatsapp:id/send",
                "com.whatsapp:id/send_btn",
                "com.whatsapp:id/conversation_send",
                "com.whatsapp.w4b:id/send",
                "com.whatsapp.w4b:id/send_btn",
                "com.whatsapp.w4b:id/conversation_send"
            )
        }

        for (id in knownIds) {
            val found = root.findAccessibilityNodeInfosByViewId(id)
            val candidate = found?.firstOrNull { it.isEnabled }
            if (candidate != null) {
                return findClickableTarget(candidate)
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
            desc.contains("enviar e-mail") ||
            desc.contains("enviar email") ||
            text == "enviar" ||
            text == "send"

        if (isSendLabel && node.isEnabled) {
            val target = findClickableTarget(node)
            if (target != null) return target
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = traverseForSendNode(child)
            if (match != null) return match
        }
        return null
    }

    private fun traverseForPlayNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val desc = node.contentDescription?.toString()?.lowercase(Locale("pt", "BR")).orEmpty()
        val text = node.text?.toString()?.lowercase(Locale("pt", "BR")).orEmpty()
        val isPlayLabel = desc == "reproduzir" ||
            desc == "tocar" ||
            desc == "play" ||
            desc.startsWith("reproduzir ") ||
            desc.startsWith("tocar ") ||
            desc.startsWith("play ") ||
            text == "reproduzir" ||
            text == "tocar" ||
            text == "play"

        if (isPlayLabel && node.isEnabled) {
            val target = findClickableTarget(node)
            if (target != null) return target
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = traverseForPlayNode(child)
            if (match != null) return match
        }
        return null
    }

    private fun traverseForWhatsAppCallNode(node: AccessibilityNodeInfo, isVideo: Boolean): AccessibilityNodeInfo? {
        val desc = node.contentDescription?.toString()?.lowercase(Locale("pt", "BR")).orEmpty()
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val inTopBar = rect.top in 0..320

        val matchesType = if (isVideo) {
            desc.contains("vídeo") || desc.contains("video")
        } else {
            (desc.contains("ligação") || desc.contains("ligacao") || desc.contains("chamada") || desc.contains("voz") || desc.contains("call")) &&
                !desc.contains("vídeo") && !desc.contains("video")
        }

        if (inTopBar && matchesType && node.isEnabled) {
            val target = findClickableTarget(node)
            if (target != null) return target
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = traverseForWhatsAppCallNode(child, isVideo)
            if (match != null) return match
        }
        return null
    }

    private fun findClickableTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isClickable && node.isEnabled) return node
        var parent = node.parent
        var depth = 0
        while (parent != null && depth < 4) {
            if (parent.isClickable && parent.isEnabled) return parent
            parent = parent.parent
            depth++
        }
        return null
    }

    private fun performClickOnNode(node: AccessibilityNodeInfo): Boolean {
        val target = findClickableTarget(node) ?: node
        return target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    override fun onInterrupt() {
        waAttempts = 0
        emailAttempts = 0
        spotifyAttempts = 0
        waCallAttempts = 0
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isRunning = false
        if (instance === this) instance = null
        MainActivity.autoSendWhatsAppPending = false
        MainActivity.autoSendEmailPending = false
        MainActivity.autoPlaySpotifyPending = false
        MainActivity.autoWhatsAppCallPending = false
        waAttempts = 0
        emailAttempts = 0
        spotifyAttempts = 0
        waCallAttempts = 0
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isRunning = false
        if (instance === this) instance = null
        MainActivity.autoSendWhatsAppPending = false
        MainActivity.autoSendEmailPending = false
        MainActivity.autoPlaySpotifyPending = false
        MainActivity.autoWhatsAppCallPending = false
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        @Volatile
        var isRunning: Boolean = false

        @Volatile
        var instance: MaxAccessibilityService? = null
    }
}
