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
    private var waAttempts = 0
    private var emailAttempts = 0
    private var spotifyAttempts = 0

    private lateinit var waRunnable: Runnable
    private lateinit var emailRunnable: Runnable
    private lateinit var spotifyRunnable: Runnable

    override fun onCreate() {
        super.onCreate()

        waRunnable = Runnable {
            if (!MainActivity.autoSendWhatsAppPending) return@Runnable
            val clicked = tryClickSendButton(isEmail = false)
            if (clicked) {
                MainActivity.autoSendWhatsAppPending = false
                waAttempts = 0
                return@Runnable
            }
            waAttempts++
            if (waAttempts <= 18) {
                handler.postDelayed(waRunnable, 400L)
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
                handler.postDelayed(emailRunnable, 400L)
            } else {
                MainActivity.autoSendEmailPending = false
                emailAttempts = 0
            }
        }

        spotifyRunnable = Runnable {
            if (!MainActivity.autoPlaySpotifyPending) return@Runnable
            val clicked = tryClickSpotifyPlay()
            if (clicked) {
                MainActivity.autoPlaySpotifyPending = false
                spotifyAttempts = 0
                return@Runnable
            }
            spotifyAttempts++
            if (spotifyAttempts <= 10) {
                handler.postDelayed(spotifyRunnable, 500L)
            } else {
                MainActivity.autoPlaySpotifyPending = false
                spotifyAttempts = 0
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isRunning = true
        instance = this
        if (MainActivity.autoSendWhatsAppPending) {
            scheduleWhatsAppClick(400L)
        }
        if (MainActivity.autoPlaySpotifyPending) {
            scheduleSpotifyPlayClick(900L)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString().orEmpty()

        if (MainActivity.autoSendWhatsAppPending) {
            if (pkg.isEmpty() || pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b") {
                scheduleWhatsAppClick(150L)
            }
        }

        if (MainActivity.autoSendEmailPending) {
            scheduleEmailClick(200L)
        }

        if (MainActivity.autoPlaySpotifyPending) {
            if (pkg.isEmpty() || pkg == "com.spotify.music") {
                scheduleSpotifyPlayClick(400L)
            }
        }
    }

    fun scheduleWhatsAppClick(delayMs: Long) {
        if (!::waRunnable.isInitialized) return
        handler.removeCallbacks(waRunnable)
        handler.postDelayed(waRunnable, delayMs)
    }

    fun scheduleSpotifyPlayClick(delayMs: Long) {
        if (!::spotifyRunnable.isInitialized) return
        handler.removeCallbacks(spotifyRunnable)
        handler.postDelayed(spotifyRunnable, delayMs)
    }

    private fun scheduleEmailClick(delayMs: Long) {
        if (!::emailRunnable.isInitialized) return
        handler.removeCallbacks(emailRunnable)
        handler.postDelayed(emailRunnable, delayMs)
    }

    private fun tryClickSendButton(isEmail: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val targetNode = findSendButtonNode(root, isEmail) ?: return false
        return performClickOnNode(targetNode)
    }

    private fun tryClickSpotifyPlay(): Boolean {
        val root = rootInActiveWindow ?: return false
        val playNode = traverseForPlayNode(root) ?: return false
        return performClickOnNode(playNode)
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
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isRunning = false
        if (instance === this) instance = null
        MainActivity.autoSendWhatsAppPending = false
        MainActivity.autoSendEmailPending = false
        MainActivity.autoPlaySpotifyPending = false
        waAttempts = 0
        emailAttempts = 0
        spotifyAttempts = 0
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isRunning = false
        if (instance === this) instance = null
        MainActivity.autoSendWhatsAppPending = false
        MainActivity.autoSendEmailPending = false
        MainActivity.autoPlaySpotifyPending = false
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
