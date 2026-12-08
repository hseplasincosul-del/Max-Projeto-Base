package com.max.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import java.util.Locale

class MaxBackgroundService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var serviceRecognizer: SpeechRecognizer? = null
    private var isServiceListening: Boolean = false

    private val listenRunnable = Runnable {
        startServiceListeningIfNeeded()
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        instance = this
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        scheduleServiceListen(350L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        isRunning = true
        instance = this
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        updateNotification(if (MainActivity.isAwake) "Escuta ativa" else "Aguardando \"Acorda\"")

        when (intent?.action) {
            ACTION_STOP_LISTENING -> {
                stopServiceListening()
            }
            ACTION_START_LISTENING, null -> {
                scheduleServiceListen(250L)
            }
        }
        return START_STICKY
    }

    fun updateNotification(statusText: String) {
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, buildNotification(statusText))
        } catch (_: Exception) {
        }
    }

    fun scheduleServiceListen(delayMs: Long) {
        handler.removeCallbacks(listenRunnable)
        handler.postDelayed(listenRunnable, delayMs)
    }

    fun stopServiceListening() {
        handler.removeCallbacks(listenRunnable)
        isServiceListening = false
        try {
            serviceRecognizer?.stopListening()
            serviceRecognizer?.cancel()
            serviceRecognizer?.destroy()
        } catch (_: Exception) {
        }
        serviceRecognizer = null
    }

    private fun startServiceListeningIfNeeded() {
        if (!MainActivity.shouldKeepListening || MainActivity.isSpeakingTts) {
            return
        }
        if (MainActivity.isActivityVisible) {
            stopServiceListening()
            return
        }
        if (isServiceListening) return

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            scheduleServiceListen(1500L)
            return
        }

        try {
            serviceRecognizer?.destroy()
        } catch (_: Exception) {
        }
        serviceRecognizer = null

        serviceRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isServiceListening = true
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    isServiceListening = false
                }

                override fun onError(error: Int) {
                    isServiceListening = false
                    if (MainActivity.shouldKeepListening && !MainActivity.isActivityVisible && !MainActivity.isSpeakingTts) {
                        scheduleServiceListen(500L)
                    }
                }

                override fun onResults(results: Bundle?) {
                    isServiceListening = false
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()

                    if (text.isNotEmpty()) {
                        MainActivity.dispatchBackgroundSpeechResult(applicationContext, text)
                    } else if (MainActivity.shouldKeepListening && !MainActivity.isActivityVisible && !MainActivity.isSpeakingTts) {
                        scheduleServiceListen(350L)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 2)
        }

        try {
            serviceRecognizer?.startListening(intent)
        } catch (_: Exception) {
            isServiceListening = false
            if (MainActivity.shouldKeepListening && !MainActivity.isActivityVisible) {
                scheduleServiceListen(800L)
            }
        }
    }

    override fun onDestroy() {
        stopServiceListening()
        isRunning = false
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String = "Ativo"): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_text, statusText))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "max_assistant_service_channel"
        const val NOTIFICATION_ID = 2026
        const val ACTION_START_LISTENING = "com.max.app.action.START_LISTENING"
        const val ACTION_STOP_LISTENING = "com.max.app.action.STOP_LISTENING"

        @Volatile
        var isRunning: Boolean = false

        @Volatile
        var instance: MaxBackgroundService? = null
    }
}
