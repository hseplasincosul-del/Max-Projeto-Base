package com.max.app

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var tvStatus: TextView
    private lateinit var viewOrb: View
    private lateinit var ringOuter: View
    private lateinit var ringInner: View
    private lateinit var orbGlowPulse: View
    private lateinit var btnSettings: TextView
    private lateinit var panelSettings: LinearLayout
    private lateinit var btnToggleListen: Button
    private var etApiKey: EditText? = null
    private var btnSaveKey: Button? = null

    private var rotateOuterAnimator: ObjectAnimator? = null
    private var rotateInnerAnimator: ObjectAnimator? = null
    private var pulseAnimator: ObjectAnimator? = null

    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var isSpeaking = false

    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningEnabled = true
    private var isAwakeSession = true
    private var isRecognizing = false
    private var isBusyRequest = false
    private var handledCurrentUtterance = false
    private var consecutiveErrors = 0
    private var lastListenStartMs = 0L
    private var busySinceMs = 0L
    private var pendingAfterPermissionsAction: (() -> Unit)? = null

    // Estados de fluxo conversacional para ações
    private var awaitingAlarmTime: Boolean = false
    private var pendingAlarmLabel: String = "Max"

    private var awaitingEmailField: String? = null // "subject" | "body"
    private var draftEmailTo: String = ""
    private var draftEmailSubject: String = ""
    private var draftEmailBody: String = ""

    private var awaitingWhatsAppMessage: Boolean = false
    private var awaitingWhatsAppCallContact: Boolean = false
    private var pendingCallIsVideo: Boolean = false
    private var draftWhatsAppTarget: String = ""
    private var draftWhatsAppPhone: String = ""
    private var draftWhatsAppMessage: String = ""

    private var pendingActionType: String? = null // "whatsapp_msg" | "whatsapp_call" | "email"
    private var pendingCallName: String = ""
    private var pendingCallPhone: String = ""

    private val mainHandler = Handler(Looper.getMainLooper())
    private val requestPermissionsCode = 101

    private val prefsName = "max_prefs"
    private val keyGeminiApi = "gemini_api_key"
    private val keyPreferencesNotes = "user_preferences_notes"
    private val geminiModel = "gemini-2.5-flash-lite"
    private val ptBrLocale = Locale("pt", "BR")

    private val maxSystemInstruction = """
        Você é o Max, um assistente pessoal em português do Brasil.
        Fale de forma natural, clara, serena e profissional, como um assistente brasileiro confiável do dia a dia, sem sotaque estrangeiro e sem soar robótico.
        Regras:
        1. Nunca use markdown, asteriscos, listas, tópicos ou emojis.
        2. Seja objetivo e natural em 1 a 2 frases curtas, ideais para leitura em voz alta.
        3. Nunca diga que não pode abrir comandos básicos de câmera, WhatsApp, e-mail, calculadora, despertador ou pesquisa na web quando houver ação disponível; seja direto e prestativo.
    """.trimIndent()

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            if (isBusyRequest && busySinceMs > 0L && (now - busySinceMs) > 18000L) {
                releaseBusyState()
                if (isListeningEnabled && !isSpeaking) {
                    recreateSpeechRecognizer()
                    scheduleNextListen(200L)
                }
            } else if (isListeningEnabled && isAwakeSession && !isSpeaking && !isBusyRequest) {
                val stalledRecognizing = isRecognizing && lastListenStartMs > 0L && (now - lastListenStartMs) > 9500L
                if (stalledRecognizing || (!isRecognizing && speechRecognizer == null)) {
                    recreateSpeechRecognizer()
                    scheduleNextListen(200L)
                }
            }
            mainHandler.postDelayed(this, 2000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        viewOrb = findViewById(R.id.viewOrb)
        ringOuter = findViewById(R.id.ringOuter)
        ringInner = findViewById(R.id.ringInner)
        orbGlowPulse = findViewById(R.id.orbGlowPulse)
        btnSettings = findViewById(R.id.btnSettings)
        panelSettings = findViewById(R.id.panelSettings)
        btnToggleListen = findViewById(R.id.btnToggleListen)
        etApiKey = findViewById(R.id.etApiKey)
        btnSaveKey = findViewById(R.id.btnSaveKey)

        startPortalAnimations()
        tts = TextToSpeech(this, this)

        val savedKey = getSavedApiKey()
        if (savedKey.isNotBlank()) {
            etApiKey?.setText(savedKey)
        }

        btnSettings.setOnClickListener {
            panelSettings.visibility = if (panelSettings.visibility == View.VISIBLE) {
                View.GONE
            } else {
                View.VISIBLE
            }
        }

        viewOrb.setOnClickListener {
            if (isSpeaking) {
                interruptSpeechAndResume()
            } else {
                toggleListeningState()
            }
        }

        btnToggleListen.setOnClickListener {
            toggleListeningState()
        }

        btnSaveKey?.setOnClickListener {
            val typedKey = etApiKey?.text?.toString()?.trim().orEmpty()
            saveApiKey(typedKey)
            panelSettings.visibility = View.GONE
            if (typedKey.isNotBlank()) {
                speakAndShow("Chave salva.")
            } else {
                speakAndShow("Chave removida.")
            }
        }

        requestCorePermissionsAndStart {
            recreateSpeechRecognizer()
            scheduleNextListen(250L)
        }

        if (isListeningEnabled) {
            MaxBackgroundService.start(this)
        }

        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.postDelayed(watchdogRunnable, 2000L)
    }

    private fun markBusy() {
        isBusyRequest = true
        busySinceMs = System.currentTimeMillis()
    }

    private fun releaseBusyState() {
        isBusyRequest = false
        busySinceMs = 0L
    }

    private fun clearPendingFlows() {
        awaitingAlarmTime = false
        awaitingEmailField = null
        awaitingWhatsAppMessage = false
        awaitingWhatsAppCallContact = false
        pendingCallIsVideo = false
        pendingActionType = null
    }

    private fun requiredCorePermissions(): Array<String> {
        return arrayOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_CONTACTS
        )
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestCorePermissionsAndStart(onReady: (() -> Unit)? = null) {
        val missing = requiredCorePermissions().filter { !hasPermission(it) }
        if (missing.isEmpty()) {
            onReady?.invoke()
        } else {
            pendingAfterPermissionsAction = onReady
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), requestPermissionsCode)
        }
    }

    private fun ensurePermission(permission: String, onGranted: () -> Unit, onDeniedMessage: String) {
        if (hasPermission(permission)) {
            onGranted()
        } else {
            pendingAfterPermissionsAction = {
                if (hasPermission(permission)) {
                    onGranted()
                } else {
                    releaseBusyState()
                    speakAndShow(onDeniedMessage)
                }
            }
            ActivityCompat.requestPermissions(this, arrayOf(permission), requestPermissionsCode)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == requestPermissionsCode) {
            val audioGranted = hasPermission(Manifest.permission.RECORD_AUDIO)
            if (!audioGranted) {
                isListeningEnabled = false
                isAwakeSession = false
                btnToggleListen.text = "Retomar escuta"
                MaxBackgroundService.stop(this)
                tvStatus.text = "Permissão de microfone negada."
                pendingAfterPermissionsAction = null
                return
            }

            if (speechRecognizer == null) {
                recreateSpeechRecognizer()
            }

            val action = pendingAfterPermissionsAction
            pendingAfterPermissionsAction = null
            if (action != null) {
                action.invoke()
            } else if (isListeningEnabled && isAwakeSession && !isSpeaking && !isBusyRequest) {
                scheduleNextListen(250L)
            }
        }
    }

    private fun interruptSpeechAndResume() {
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        isSpeaking = false
        releaseBusyState()
        if (isListeningEnabled && isAwakeSession) {
            tvStatus.text = "Ouvindo..."
            scheduleNextListen(150L)
        }
    }

    private fun startPortalAnimations() {
        rotateOuterAnimator = ObjectAnimator.ofFloat(ringOuter, View.ROTATION, 0f, 360f).apply {
            duration = 24000
            repeatCount = ObjectAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }

        rotateInnerAnimator = ObjectAnimator.ofFloat(ringInner, View.ROTATION, 0f, -360f).apply {
            duration = 16000
            repeatCount = ObjectAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }

        val scaleX = PropertyValuesHolder.ofFloat(View.SCALE_X, 0.92f, 1.08f)
        val scaleY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.92f, 1.08f)
        val alpha = PropertyValuesHolder.ofFloat(View.ALPHA, 0.2f, 0.5f)

        pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(orbGlowPulse, scaleX, scaleY, alpha).apply {
            duration = 2200
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun setSleepModeVisual(sleeping: Boolean) {
        if (sleeping) {
            btnToggleListen.text = "Acordar Max"
            rotateOuterAnimator?.pause()
            rotateInnerAnimator?.pause()
            pulseAnimator?.pause()
            viewOrb.alpha = 0.25f
            ringOuter.alpha = 0.3f
            ringInner.alpha = 0.25f
        } else {
            btnToggleListen.text = "Colocar pra dormir"
            viewOrb.alpha = 1.0f
            ringOuter.alpha = 1.0f
            ringInner.alpha = 0.75f
            rotateOuterAnimator?.resume()
            rotateInnerAnimator?.resume()
            pulseAnimator?.resume()
        }
    }

    private fun currentGreetingWord(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when {
            hour < 12 -> "Bom dia"
            hour < 18 -> "Boa tarde"
            else -> "Boa noite"
        }
    }

    private fun putMaxToSleep(speakConfirmation: Boolean = true) {
        isAwakeSession = false
        isListeningEnabled = false
        clearPendingFlows()
        releaseBusyState()
        stopListeningOnly()
        MaxBackgroundService.stop(this)
        setSleepModeVisual(true)
        if (speakConfirmation) {
            speakAndShow("Tudo bem, Sr. Macsuell. Até amanhã. Precisando, só chamar.")
        } else {
            tvStatus.text = "Dormindo. Diga \"Acorda, Max\" ou toque no portal."
        }
    }

    private fun wakeMaxUp(speakConfirmation: Boolean = true, explicitGreeting: String = "") {
        isListeningEnabled = true
        isAwakeSession = true
        releaseBusyState()
        consecutiveErrors = 0
        MaxBackgroundService.start(this)
        setSleepModeVisual(false)
        recreateSpeechRecognizer()
        if (speakConfirmation) {
            val greeting = if (explicitGreeting.isNotBlank()) explicitGreeting else currentGreetingWord()
            speakAndShow("$greeting, Sr. Macsuell. Tudo bem? No que eu posso te ajudar?")
        } else {
            tvStatus.text = "Ouvindo..."
            scheduleNextListen(180L)
        }
    }

    private fun toggleListeningState() {
        if (isListeningEnabled && isAwakeSession) {
            putMaxToSleep(speakConfirmation = true)
        } else {
            wakeMaxUp(speakConfirmation = true)
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(ptBrLocale)
            selectBrazilianFemaleVoice()
            tts?.setSpeechRate(1.01f)
            tts?.setPitch(1.04f)
            isTtsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isSpeaking = true
                    stopListeningOnly()
                }

                override fun onDone(utteranceId: String?) {
                    isSpeaking = false
                    if (isListeningEnabled && isAwakeSession && !isBusyRequest) {
                        runOnUiThread { tvStatus.text = "Ouvindo..." }
                        scheduleNextListen(220L)
                    } else if (!isAwakeSession) {
                        runOnUiThread { tvStatus.text = "Dormindo. Diga \"Acorda, Max\" ou toque no portal." }
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    isSpeaking = false
                    if (isListeningEnabled && isAwakeSession && !isBusyRequest) {
                        scheduleNextListen(320L)
                    }
                }
            })
        }
    }

    private fun selectBrazilianFemaleVoice() {
        try {
            tts?.language = ptBrLocale
            val voices = tts?.voices ?: return
            val brVoices = voices.filter { v ->
                v.locale?.language?.equals("pt", ignoreCase = true) == true &&
                    v.locale?.country?.equals("BR", ignoreCase = true) == true
            }
            val pool = if (brVoices.isNotEmpty()) brVoices else {
                voices.filter { v -> v.locale?.language?.equals("pt", ignoreCase = true) == true }
            }
            if (pool.isEmpty()) return

            val chosen = pool.maxByOrNull { v ->
                val name = v.name.lowercase(Locale.ROOT)
                var score = 0
                if (v.locale?.country?.equals("BR", ignoreCase = true) == true) score += 30
                if (name.contains("female") || name.contains("feminina") || name.contains("pt-br-x-ptd") || name.contains("pt-br-x-ptc")) score += 20
                if (name.contains("network") || name.contains("neural") || name.contains("wavenet")) score += 10
                if (!v.isNetworkConnectionRequired) score += 6
                if (v.quality >= Voice.QUALITY_HIGH) score += 8
                score
            }
            if (chosen != null) {
                tts?.voice = chosen
            }
        } catch (_: Exception) {
        }
    }

    private fun getSavedApiKey(): String {
        val prefs = getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        return prefs.getString(keyGeminiApi, "").orEmpty().trim()
    }

    private fun saveApiKey(apiKey: String) {
        val prefs = getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        prefs.edit().putString(keyGeminiApi, apiKey.trim()).apply()
    }

    private fun getSavedPreferencesNote(): String {
        val prefs = getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        return prefs.getString(keyPreferencesNotes, "").orEmpty().trim()
    }

    private fun savePreferencesNote(note: String) {
        val prefs = getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        prefs.edit().putString(keyPreferencesNotes, note.trim()).apply()
    }

    private fun recreateSpeechRecognizer() {
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
        isRecognizing = false

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            tvStatus.text = "Reconhecimento de voz indisponível."
            return
        }

        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isRecognizing = true
                    handledCurrentUtterance = false
                    lastListenStartMs = System.currentTimeMillis()
                }

                override fun onBeginningOfSpeech() {}

                override fun onRmsChanged(rmsdB: Float) {
                    if (isListeningEnabled && isAwakeSession && !isSpeaking && !isBusyRequest) {
                        val boost = 1.0f + (rmsdB.coerceIn(0f, 12f) * 0.035f)
                        viewOrb.scaleX = boost
                        viewOrb.scaleY = boost
                        orbGlowPulse.scaleX = boost * 1.2f
                        orbGlowPulse.scaleY = boost * 1.2f
                    }
                }

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    isRecognizing = false
                    viewOrb.scaleX = 1.0f
                    viewOrb.scaleY = 1.0f
                    orbGlowPulse.scaleX = 1.0f
                    orbGlowPulse.scaleY = 1.0f
                }

                override fun onError(error: Int) {
                    isRecognizing = false
                    viewOrb.scaleX = 1.0f
                    viewOrb.scaleY = 1.0f
                    orbGlowPulse.scaleX = 1.0f
                    orbGlowPulse.scaleY = 1.0f

                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        consecutiveErrors = 0
                    } else {
                        consecutiveErrors++
                    }

                    if (consecutiveErrors >= 3) {
                        consecutiveErrors = 0
                        recreateSpeechRecognizer()
                    }

                    if (isListeningEnabled && isAwakeSession && !isSpeaking && !isBusyRequest && !handledCurrentUtterance) {
                        val delay = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 180L
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 650L
                            else -> 450L
                        }
                        scheduleNextListen(delay)
                    }
                }

                override fun onResults(results: Bundle?) {
                    isRecognizing = false
                    consecutiveErrors = 0
                    viewOrb.scaleX = 1.0f
                    viewOrb.scaleY = 1.0f
                    orbGlowPulse.scaleX = 1.0f
                    orbGlowPulse.scaleY = 1.0f
                    if (handledCurrentUtterance) return

                    val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val bestMatch = pickBestCandidate(candidates)

                    if (bestMatch.isNotBlank()) {
                        handledCurrentUtterance = true
                        handleSpokenInput(bestMatch)
                    } else if (isListeningEnabled && isAwakeSession && !isSpeaking && !isBusyRequest) {
                        scheduleNextListen(180L)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partials = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val partialText = partials.firstOrNull()?.trim().orEmpty()
                    if (partialText.isNotBlank() && isAwakeSession && !isSpeaking && !isBusyRequest) {
                        runOnUiThread { tvStatus.text = partialText }
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    private fun pickBestCandidate(candidates: List<String>): String {
        if (candidates.isEmpty()) return ""
        for (item in candidates) {
            val trimmed = item.trim()
            if (trimmed.isNotBlank()) {
                val norm = normalizeText(trimmed)
                if (isWakeTrigger(norm) || isSleepTrigger(norm) || hasWakeWord(norm)) {
                    return trimmed
                }
            }
        }
        return candidates.first().trim()
    }

    private fun normalizeText(text: String): String {
        val noAccents = Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        return noAccents.lowercase(ptBrLocale).trim()
    }

    private fun isWakeTrigger(normalizedText: String): Boolean {
        return normalizedText.contains("acorda max") ||
            normalizedText.contains("acorda macks") ||
            normalizedText.contains("acorda maks") ||
            normalizedText.contains("acordar max")
    }

    private fun isSleepTrigger(normalizedText: String): Boolean {
        return normalizedText.contains("hora de dormir") ||
            normalizedText.contains("vai dormir") ||
            normalizedText.contains("pode dormir") ||
            normalizedText.contains("dormir max")
    }

    private fun hasWakeWord(normalizedText: String): Boolean {
        return Regex("\\b(max|macks|maks)\\b").containsMatchIn(normalizedText)
    }

    private fun scheduleNextListen(delayMs: Long) {
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed(watchdogRunnable, 2000L)

        if (!isListeningEnabled || !isAwakeSession || isSpeaking || isBusyRequest) return

        mainHandler.postDelayed({
            if (!isListeningEnabled || !isAwakeSession || isSpeaking || isBusyRequest) return@postDelayed
            if (!hasPermission(Manifest.permission.RECORD_AUDIO)) return@postDelayed

            if (speechRecognizer == null) {
                recreateSpeechRecognizer()
            }

            if (isRecognizing) {
                recreateSpeechRecognizer()
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 950L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 750L)
            }

            try {
                isRecognizing = true
                handledCurrentUtterance = false
                lastListenStartMs = System.currentTimeMillis()
                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                isRecognizing = false
                recreateSpeechRecognizer()
                scheduleNextListen(500L)
            }
        }, delayMs)
    }

    private fun stopListeningOnly() {
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed(watchdogRunnable, 2000L)
        isRecognizing = false
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
        } catch (_: Exception) {
        }
    }

    private fun handleSpokenInput(spokenText: String) {
        val normalized = normalizeText(spokenText)

        if (isSleepTrigger(normalized)) {
            putMaxToSleep(speakConfirmation = true)
            return
        }

        if (isWakeTrigger(normalized)) {
            val explicitGreeting = when {
                normalized.contains("bom dia") -> "Bom dia"
                normalized.contains("boa tarde") -> "Boa tarde"
                normalized.contains("boa noite") -> "Boa noite"
                else -> ""
            }
            val afterWake = spokenText
                .replace(Regex("(?iu).*?(acorda|acordar)[,\\s]+(max|macks|maks)"), "")
                .trim(',', ' ', '.', '?', '!')

            if (afterWake.isBlank()) {
                wakeMaxUp(speakConfirmation = true, explicitGreeting = explicitGreeting)
                return
            }

            wakeMaxUp(speakConfirmation = false)
            processActiveCommand(afterWake, "")
            return
        }

        if (!isListeningEnabled || !isAwakeSession) {
            return
        }

        val greetingPrefix = when {
            normalized.contains("bom dia") -> "Bom dia. "
            normalized.contains("boa tarde") -> "Boa tarde. "
            normalized.contains("boa noite") -> "Boa noite. "
            else -> ""
        }

        val cleanedCommand = spokenText
            .replace(Regex("(?iu)\\b(bom dia|boa tarde|boa noite),?\\s*(max|macks|maks)\\b"), "")
            .replace(Regex("(?iu)\\b(max|macks|maks)\\b"), "")
            .trim(',', ' ', '.', '?', '!')

        if (cleanedCommand.isBlank()) {
            val reply = if (greetingPrefix.isNotBlank()) {
                "${greetingPrefix}Como posso te ajudar?"
            } else {
                "Estou ouvindo."
            }
            speakAndShow(reply)
            return
        }

        processActiveCommand(cleanedCommand, greetingPrefix)
    }

    private fun isAffirmative(norm: String): Boolean {
        return norm == "sim" ||
            norm == "enviar" ||
            norm.startsWith("sim ") ||
            norm.startsWith("enviar ") ||
            norm.contains("pode enviar") ||
            norm.contains("pode mandar") ||
            norm.contains("pode ligar") ||
            norm.contains("confirmo") ||
            norm.contains("manda ver") ||
            norm.contains("isso") ||
            norm.endsWith(" enviar") ||
            norm.endsWith(" ligar")
    }

    private fun isNegative(norm: String): Boolean {
        return norm == "nao" ||
            norm.startsWith("nao ") ||
            norm.contains("cancelar") ||
            norm.contains("cancela") ||
            norm.contains("nao envia") ||
            norm.contains("nao liga")
    }

    private fun processActiveCommand(commandOnly: String, greetingPrefix: String) {
        val norm = normalizeText(commandOnly)

        // Confirmação pendente para enviar WhatsApp, ligar ou e-mail
        if (pendingActionType != null) {
            if (isNegative(norm)) {
                val actionLabel = when (pendingActionType) {
                    "whatsapp_msg" -> "envio da mensagem"
                    "whatsapp_call" -> "ligação"
                    "email" -> "envio do e-mail"
                    else -> "ação"
                }
                pendingActionType = null
                pendingCallIsVideo = false
                speakAndShow("${greetingPrefix}Ok, cancelei o $actionLabel.")
                return
            }

            if (isAffirmative(norm)) {
                val action = pendingActionType
                val isVideo = pendingCallIsVideo
                pendingActionType = null
                pendingCallIsVideo = false
                when (action) {
                    "whatsapp_msg" -> {
                        executeWhatsAppMessage(draftWhatsAppTarget, draftWhatsAppPhone, draftWhatsAppMessage, greetingPrefix)
                    }
                    "whatsapp_call" -> {
                        executeWhatsAppCall(pendingCallName, pendingCallPhone, isVideo, greetingPrefix)
                    }
                    "email" -> {
                        executeEmailIntent(draftEmailTo, draftEmailSubject, draftEmailBody, greetingPrefix)
                    }
                }
                return
            }
        }

        // Aguardando contato para ligação no WhatsApp
        if (awaitingWhatsAppCallContact) {
            awaitingWhatsAppCallContact = false
            val isVideo = pendingCallIsVideo
            pendingCallIsVideo = false
            ensurePermission(
                Manifest.permission.READ_CONTACTS,
                onGranted = {
                    val match = findContactByNameOrAlias(commandOnly)
                    if (match != null) {
                        pendingCallName = match.displayName
                        pendingCallPhone = match.phoneDigits
                        pendingCallIsVideo = isVideo
                        pendingActionType = "whatsapp_call"
                        val tipoChamada = if (isVideo) "ligação de vídeo" else "ligação"
                        speakAndShow("${greetingPrefix}Quer que eu faça a $tipoChamada no WhatsApp para ${match.displayName}?")
                    } else {
                        speakAndShow("${greetingPrefix}Não encontrei $commandOnly nos seus contatos.")
                    }
                },
                onDeniedMessage = "${greetingPrefix}Preciso da permissão de contatos para buscar quem você quer chamar."
            )
            return
        }

        // Aguardando horário para colocar o alarme
        if (awaitingAlarmTime) {
            if (isNegative(norm)) {
                awaitingAlarmTime = false
                speakAndShow("${greetingPrefix}Ok, alarme cancelado.")
                return
            }
            val parsedTime = extractTimeFromText(norm)
            if (parsedTime != null) {
                awaitingAlarmTime = false
                setAlarmIntent(parsedTime.first, parsedTime.second, pendingAlarmLabel, greetingPrefix)
            } else {
                speakAndShow("${greetingPrefix}Não entendi o horário. Diga, por exemplo, sete horas ou sete e trinta.")
            }
            return
        }

        // Aguardando texto da mensagem do WhatsApp
        if (awaitingWhatsAppMessage) {
            awaitingWhatsAppMessage = false
            draftWhatsAppMessage = commandOnly
            pendingActionType = "whatsapp_msg"
            val dest = if (draftWhatsAppTarget.isNotBlank()) " para $draftWhatsAppTarget" else ""
            speakAndShow("${greetingPrefix}A mensagem$dest ficou: \"$commandOnly\". Quer que eu envie?")
            return
        }

        // Aguardando assunto ou corpo do e-mail
        if (awaitingEmailField == "subject") {
            draftEmailSubject = commandOnly
            awaitingEmailField = "body"
            speakAndShow("${greetingPrefix}Assunto anotado. Agora diga o texto do e-mail.")
            return
        }

        if (awaitingEmailField == "body") {
            draftEmailBody = commandOnly
            awaitingEmailField = null
            pendingActionType = "email"
            val subjInfo = if (draftEmailSubject.isNotBlank()) " com assunto \"$draftEmailSubject\"" else ""
            speakAndShow("${greetingPrefix}E-mail preparado$subjInfo. Quer que eu abra para você enviar?")
            return
        }

        if (handleLocalCommand(commandOnly, greetingPrefix)) {
            return
        }

        val apiKey = getSavedApiKey()
        if (apiKey.isBlank()) {
            speakAndShow("${greetingPrefix}Configure sua chave da API na engrenagem acima para consultas gerais.")
            return
        }

        markBusy()
        stopListeningOnly()
        tvStatus.text = "Processando..."
        queryGemini(apiKey, commandOnly, greetingPrefix)
    }

    private fun handleLocalCommand(command: String, greetingPrefix: String): Boolean {
        val cmdLower = normalizeText(command)

        // Hora e data
        if (cmdLower.contains("que horas") || cmdLower == "horas" || cmdLower == "hora") {
            val horaFormatada = SimpleDateFormat("HH:mm", ptBrLocale).format(Date())
            speakAndShow("${greetingPrefix}Agora são $horaFormatada.")
            return true
        }

        if (cmdLower.contains("que dia") || cmdLower.contains("data de hoje") || cmdLower == "data") {
            val dataFormatada = SimpleDateFormat("dd 'de' MMMM 'de' yyyy", ptBrLocale).format(Date())
            speakAndShow("${greetingPrefix}Hoje é $dataFormatada.")
            return true
        }

        // Clima e localização
        if (cmdLower.contains("clima") || cmdLower.contains("tempo agora") || cmdLower.contains("previsao do tempo") || cmdLower.contains("temperatura")) {
            fetchCurrentWeather(greetingPrefix)
            return true
        }

        if (cmdLower.contains("onde estou") || cmdLower.contains("minha localizacao") || cmdLower.contains("meu local")) {
            fetchCurrentLocationName(greetingPrefix)
            return true
        }

        // Tirar foto automaticamente sem depender de tocar no botão da câmera
        val wantsFrontCamera = cmdLower.contains("frontal") ||
            cmdLower.contains("selfie") ||
            cmdLower.contains("minha cara") ||
            cmdLower.contains("meu rosto")
        val wantsCamera = wantsFrontCamera ||
            cmdLower.contains("camera") ||
            cmdLower.contains("foto") ||
            cmdLower.contains("fotografa") ||
            cmdLower.contains("fotografar")
        if (wantsCamera) {
            capturePhotoAutomatically(useFront = wantsFrontCamera, greetingPrefix = greetingPrefix)
            return true
        }

        // Calculadora e cálculos
        val mathResult = tryEvaluateMathExpression(cmdLower)
        if (mathResult != null) {
            speakAndShow("${greetingPrefix}O resultado é $mathResult.")
            return true
        }

        if (cmdLower.contains("calculadora")) {
            openCalculatorApp(greetingPrefix)
            return true
        }

        // Despertador (pergunta a hora se não vier na frase, coloca hora ou cancela)
        if (cmdLower.contains("despertador") || cmdLower.contains("alarme")) {
            if (cmdLower.contains("cancelar") || cmdLower.contains("desativar") || cmdLower.contains("apagar")) {
                dismissAlarmIntent(greetingPrefix)
                return true
            }
            val parsedTime = extractTimeFromText(cmdLower)
            if (parsedTime != null) {
                val label = extractAlarmLabel(cmdLower)
                setAlarmIntent(parsedTime.first, parsedTime.second, label, greetingPrefix)
                return true
            }
            pendingAlarmLabel = extractAlarmLabel(cmdLower)
            awaitingAlarmTime = true
            speakAndShow("${greetingPrefix}Para que horas você quer colocar o alarme?")
            return true
        }

        // Ligação normal ou ligação de vídeo no WhatsApp
        val isWhatsAppCallIntent = (cmdLower.contains("ligar") || cmdLower.contains("ligacao")) && cmdLower.contains("whatsapp")
        if (isWhatsAppCallIntent) {
            val isVideoCall = cmdLower.contains("video") || cmdLower.contains("chamada de video")
            val rawTarget = extractCallTargetName(command)
            if (rawTarget.isBlank()) {
                pendingCallIsVideo = isVideoCall
                awaitingWhatsAppCallContact = true
                speakAndShow("${greetingPrefix}Para qual contato você quer fazer a ligação${if (isVideoCall) " de vídeo" else ""} no WhatsApp?")
                return true
            }
            ensurePermission(
                Manifest.permission.READ_CONTACTS,
                onGranted = {
                    val match = findContactByNameOrAlias(rawTarget)
                    if (match != null) {
                        pendingCallName = match.displayName
                        pendingCallPhone = match.phoneDigits
                        pendingCallIsVideo = isVideoCall
                        pendingActionType = "whatsapp_call"
                        val tipoChamada = if (isVideoCall) "ligação de vídeo" else "ligação"
                        speakAndShow("${greetingPrefix}Quer que eu faça a $tipoChamada no WhatsApp para ${match.displayName}?")
                    } else {
                        pendingCallIsVideo = isVideoCall
                        awaitingWhatsAppCallContact = true
                        speakAndShow("${greetingPrefix}Não encontrei $rawTarget nos contatos. Qual o nome do contato?")
                    }
                },
                onDeniedMessage = "${greetingPrefix}Preciso da permissão de contatos para buscar quem você quer chamar."
            )
            return true
        }

        // Mensagem no WhatsApp (com confirmação antes de enviar)
        if (cmdLower.contains("whatsapp") || cmdLower.contains("zap")) {
            val parsedMsg = extractWhatsAppTargetAndMessage(command)
            if (parsedMsg != null) {
                val (targetName, msgText) = parsedMsg
                ensurePermission(
                    Manifest.permission.READ_CONTACTS,
                    onGranted = {
                        val match = if (targetName.isNotBlank()) findContactByNameOrAlias(targetName) else null
                        if (targetName.isNotBlank() && match == null) {
                            speakAndShow("${greetingPrefix}Não encontrei $targetName nos seus contatos.")
                            return@ensurePermission
                        }
                        draftWhatsAppTarget = match?.displayName ?: targetName
                        draftWhatsAppPhone = match?.phoneDigits.orEmpty()
                        if (msgText.isNotBlank()) {
                            draftWhatsAppMessage = msgText
                            pendingActionType = "whatsapp_msg"
                            val dest = if (draftWhatsAppTarget.isNotBlank()) " para ${draftWhatsAppTarget}" else ""
                            speakAndShow("${greetingPrefix}Mensagem$dest: \"$msgText\". Quer que eu envie?")
                        } else {
                            awaitingWhatsAppMessage = true
                            val dest = if (draftWhatsAppTarget.isNotBlank()) " para ${draftWhatsAppTarget}" else ""
                            speakAndShow("${greetingPrefix}Qual mensagem você quer enviar$dest no WhatsApp?")
                        }
                    },
                    onDeniedMessage = "${greetingPrefix}Preciso da permissão de contatos para localizar o contato no WhatsApp."
                )
                return true
            }

            if (cmdLower.contains("mensagem") || cmdLower.contains("escrever") || cmdLower.contains("mandar")) {
                draftWhatsAppTarget = ""
                draftWhatsAppPhone = ""
                awaitingWhatsAppMessage = true
                speakAndShow("${greetingPrefix}Qual é a mensagem?")
                return true
            }

            openWhatsAppApp(greetingPrefix)
            return true
        }

        // E-mail (com confirmação antes de abrir para envio)
        if (cmdLower.contains("email") || cmdLower.contains("e-mail") || cmdLower.contains("correio")) {
            if (cmdLower.contains("assunto")) {
                val subj = command.substringAfter("assunto", "").replace(Regex("(?iu)^\\s*(de|sobre|e|:|-)+\\s*"), "").trim()
                if (subj.isNotBlank()) {
                    draftEmailSubject = subj
                    if (draftEmailBody.isNotBlank()) {
                        pendingActionType = "email"
                        speakAndShow("${greetingPrefix}Assunto \"$subj\" definido. Quer que eu abra o e-mail para enviar?")
                    } else {
                        awaitingEmailField = "body"
                        speakAndShow("${greetingPrefix}Assunto definido como $subj. Agora diga o texto do e-mail.")
                    }
                } else {
                    awaitingEmailField = "subject"
                    speakAndShow("${greetingPrefix}Qual é o assunto do e-mail?")
                }
                return true
            }

            if (cmdLower.contains("corpo") || cmdLower.contains("texto") || cmdLower.contains("mensagem")) {
                val body = command.substringAfter("corpo", "")
                    .ifBlank { command.substringAfter("texto", "") }
                    .ifBlank { command.substringAfter("mensagem", "") }
                    .replace(Regex("(?iu)^\\s*(do e-mail|do email|e|:|-)+\\s*"), "")
                    .trim()
                if (body.isNotBlank()) {
                    draftEmailBody = body
                    pendingActionType = "email"
                    speakAndShow("${greetingPrefix}Texto anotado. Quer que eu abra o e-mail para enviar?")
                } else {
                    awaitingEmailField = "body"
                    speakAndShow("${greetingPrefix}O que você quer escrever no corpo do e-mail?")
                }
                return true
            }

            if (cmdLower.contains("enviar") || cmdLower.contains("escrever")) {
                val recipient = extractEmailRecipient(command)
                if (recipient.isNotBlank()) {
                    draftEmailTo = recipient
                }
                if (draftEmailSubject.isBlank()) {
                    awaitingEmailField = "subject"
                    speakAndShow("${greetingPrefix}Certo, qual é o assunto do e-mail?")
                } else if (draftEmailBody.isBlank()) {
                    awaitingEmailField = "body"
                    speakAndShow("${greetingPrefix}Qual é o texto do e-mail?")
                } else {
                    pendingActionType = "email"
                    speakAndShow("${greetingPrefix}Tudo pronto no rascunho. Quer que eu abra o e-mail para enviar?")
                }
                return true
            }

            openEmailApp(greetingPrefix)
            return true
        }

        // Pesquisar na internet ou abrir navegador
        if (cmdLower.startsWith("pesquisar ") || cmdLower.startsWith("pesquise ") ||
            cmdLower.startsWith("buscar ") || cmdLower.startsWith("busque ") ||
            cmdLower.startsWith("procurar ") || cmdLower.contains("na internet") || cmdLower.contains("no google")
        ) {
            val query = cmdLower
                .replace(Regex("\\b(pesquisar|pesquise|buscar|busque|procurar|na internet|no google|por)\\b"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (query.isNotBlank()) {
                searchWebIntent(query, greetingPrefix)
                return true
            }
        }

        if (cmdLower.contains("abrir internet") || cmdLower.contains("abrir navegador") || cmdLower.contains("abrir google")) {
            openBrowserApp(greetingPrefix)
            return true
        }

        // Notas rápidas locais
        if (cmdLower.startsWith("lembre que ") || cmdLower.startsWith("anote que ")) {
            val note = command.substringAfter("que ", "").trim()
            if (note.isNotBlank()) {
                savePreferencesNote(note)
                speakAndShow("${greetingPrefix}Anotado: $note.")
                return true
            }
        }

        if (cmdLower.contains("o que voce anotou") || cmdLower.contains("minha anotacao")) {
            val saved = getSavedPreferencesNote()
            val msg = if (saved.isNotBlank()) "Você anotou: $saved." else "Nenhuma anotação salva."
            speakAndShow("${greetingPrefix}$msg")
            return true
        }

        if (cmdLower.contains("apagar anotacao") || cmdLower.contains("limpar anotacao")) {
            savePreferencesNote("")
            speakAndShow("${greetingPrefix}Anotação apagada.")
            return true
        }

        return false
    }

    // --- Acessibilidade e ações automáticas ---

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expectedComponent = "$packageName/${MaxAccessibilityService::class.java.name}"
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabledServices.split(':').any { it.equals(expectedComponent, ignoreCase = true) }
    }

    private fun openAccessibilitySettings() {
        try {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    // --- Captura automática de foto via Camera2 ---

    private fun capturePhotoAutomatically(useFront: Boolean, greetingPrefix: String) {
        ensurePermission(
            Manifest.permission.CAMERA,
            onGranted = {
                markBusy()
                stopListeningOnly()
                tvStatus.text = "Tirando foto..."
                speakAndShow("${greetingPrefix}Tirando a foto.")

                mainHandler.postDelayed({
                    val cameraManager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                    if (cameraManager == null) {
                        releaseBusyState()
                        speakAndShow("Não consegui acessar a câmera.")
                        return@postDelayed
                    }

                    val desiredFacing = if (useFront) {
                        CameraCharacteristics.LENS_FACING_FRONT
                    } else {
                        CameraCharacteristics.LENS_FACING_BACK
                    }

                    var selectedCameraId: String? = null
                    try {
                        for (id in cameraManager.cameraIdList) {
                            val chars = cameraManager.getCameraCharacteristics(id)
                            val facing = chars.get(CameraCharacteristics.LENS_FACING)
                            if (facing == desiredFacing) {
                                selectedCameraId = id
                                break
                            }
                        }
                        if (selectedCameraId == null && cameraManager.cameraIdList.isNotEmpty()) {
                            selectedCameraId = cameraManager.cameraIdList.first()
                        }
                    } catch (_: Exception) {
                    }

                    val camId = selectedCameraId
                    if (camId == null) {
                        releaseBusyState()
                        speakAndShow("Nenhuma câmera disponível no aparelho.")
                        return@postDelayed
                    }

                    val bgThread = HandlerThread("MaxCameraThread").apply { start() }
                    val bgHandler = Handler(bgThread.looper)
                    val imageReader = ImageReader.newInstance(1280, 720, ImageFormat.JPEG, 2)

                    var finished = false
                    fun finishCamera(message: String, cameraDevice: CameraDevice?) {
                        if (finished) return
                        finished = true
                        try {
                            cameraDevice?.close()
                        } catch (_: Exception) {
                        }
                        try {
                            imageReader.close()
                        } catch (_: Exception) {
                        }
                        bgThread.quitSafely()
                        runOnUiThread {
                            releaseBusyState()
                            speakAndShow(message)
                        }
                    }

                    imageReader.setOnImageAvailableListener({ reader ->
                        val image = reader.acquireLatestImage()
                        if (image != null) {
                            try {
                                val buffer = image.planes[0].buffer
                                val bytes = ByteArray(buffer.remaining())
                                buffer.get(bytes)
                                val savedUri = saveJpegBytesToGallery(bytes)
                                image.close()
                                val msg = if (savedUri != null) {
                                    "Pronto, foto tirada e salva."
                                } else {
                                    "Foto tirada."
                                }
                                finishCamera(msg, null)
                            } catch (_: Exception) {
                                image.close()
                                finishCamera("Não consegui salvar a foto.", null)
                            }
                        }
                    }, bgHandler)

                    try {
                        if (!hasPermission(Manifest.permission.CAMERA)) {
                            finishCamera("Sem permissão da câmera.", null)
                            return@postDelayed
                        }
                        cameraManager.openCamera(camId, object : CameraDevice.StateCallback() {
                            override fun onOpened(device: CameraDevice) {
                                try {
                                    val captureBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                        addTarget(imageReader.surface)
                                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                    }
                                    device.createCaptureSession(
                                        listOf(imageReader.surface),
                                        object : CameraCaptureSession.StateCallback() {
                                            override fun onConfigured(session: CameraCaptureSession) {
                                                try {
                                                    session.capture(captureBuilder.build(), object : CameraCaptureSession.CaptureCallback() {
                                                        override fun onCaptureCompleted(
                                                            session: CameraCaptureSession,
                                                            request: CaptureRequest,
                                                            result: android.hardware.camera2.TotalCaptureResult
                                                        ) {
                                                            bgHandler.postDelayed({
                                                                finishCamera("Foto tirada.", device)
                                                            }, 1200L)
                                                        }
                                                    }, bgHandler)
                                                } catch (_: Exception) {
                                                    finishCamera("Não consegui capturar a foto.", device)
                                                }
                                            }

                                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                                finishCamera("Falha ao configurar a câmera.", device)
                                            }
                                        },
                                        bgHandler
                                    )
                                } catch (_: Exception) {
                                    finishCamera("Erro ao iniciar captura da foto.", device)
                                }
                            }

                            override fun onDisconnected(device: CameraDevice) {
                                finishCamera("Câmera desconectada.", device)
                            }

                            override fun onError(device: CameraDevice, error: Int) {
                                finishCamera("Erro ao abrir a câmera.", device)
                            }
                        }, bgHandler)
                    } catch (_: Exception) {
                        finishCamera("Não consegui tirar a foto agora.", null)
                    }
                }, 300L)
            },
            onDeniedMessage = "${greetingPrefix}Preciso da permissão da câmera para tirar foto."
        )
    }

    private fun saveJpegBytesToGallery(bytes: ByteArray): Uri? {
        return try {
            val bitmap: Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            val filename = "Max_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Max")
                }
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            contentResolver.openOutputStream(uri)?.use { out ->
                if (bitmap != null) {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                } else {
                    out.write(bytes)
                }
            }
            bitmap?.recycle()
            uri
        } catch (_: Exception) {
            null
        }
    }

    // --- Contatos & Diferenciação de variações (mamãe / mãe / mamai etc.) ---

    private data class ContactMatch(
        val displayName: String,
        val phoneDigits: String
    )

    private fun aliasGroupForTerm(normalizedTerm: String): Set<String> {
        val tokens = normalizedTerm.split(Regex("\\s+")).filter { it.isNotBlank() }
        val joined = tokens.joinToString(" ")

        val motherAliases = setOf("mamae", "mae", "mamai", "mami", "mãe", "mamãe")
        val fatherAliases = setOf("papai", "pai", "papi")
        val grandmaAliases = setOf("vovo", "avo", "vovozinha", "avozinha")
        val grandpaAliases = setOf("vovo", "avo", "vovozinho", "avozinho")

        return when {
            tokens.any { it in motherAliases } || joined in motherAliases -> motherAliases
            tokens.any { it in fatherAliases } || joined in fatherAliases -> fatherAliases
            tokens.any { it in grandmaAliases } || joined in grandmaAliases -> grandmaAliases
            tokens.any { it in grandpaAliases } || joined in grandpaAliases -> grandpaAliases
            else -> setOf(joined)
        }
    }

    private fun extractCallTargetName(command: String): String {
        val cleaned = normalizeText(command)
            .replace(Regex("\\b(ligar|ligue|ligacao|fazer|chamar|chame|chamada|de|video|para|no|na|pelo|pela|whatsapp|zap)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned
    }

    private fun extractWhatsAppTargetAndMessage(command: String): Pair<String, String>? {
        val norm = normalizeText(command)
        val paraIndex = norm.indexOf(" para ")
        val dizendoIndex = norm.indexOf(" dizendo ")
        val falandoIndex = norm.indexOf(" falando ")
        val mensagemIndex = norm.indexOf(" mensagem ")

        if (paraIndex >= 0) {
            val afterPara = command.substring(paraIndex + 6).trim()
            val splitMarkers = listOf(" dizendo ", " falando ", " que ")
            for (marker in splitMarkers) {
                val idx = normalizeText(afterPara).indexOf(marker)
                if (idx > 0) {
                    val namePart = afterPara.substring(0, idx).replace(Regex("(?iu)\\b(no whatsapp|pelo whatsapp|no zap)\\b"), "").trim()
                    val msgPart = afterPara.substring(idx + marker.length).trim()
                    if (namePart.isNotBlank()) return Pair(namePart, msgPart)
                }
            }
            val cleanName = afterPara.replace(Regex("(?iu)\\b(no whatsapp|pelo whatsapp|no zap)\\b"), "").trim()
            if (cleanName.isNotBlank()) return Pair(cleanName, "")
        }

        if (dizendoIndex >= 0 || falandoIndex >= 0 || mensagemIndex >= 0 || norm.contains("escrever") || norm.contains("mandar")) {
            return Pair("", "")
        }
        return null
    }

    private fun extractEmailRecipient(command: String): String {
        val emailMatch = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}").find(command)
        if (emailMatch != null) return emailMatch.value
        val norm = normalizeText(command)
        val idx = norm.indexOf(" para ")
        if (idx >= 0) {
            return command.substring(idx + 6)
                .substringBefore(" assunto ")
                .substringBefore(" corpo ")
                .substringBefore(" dizendo ")
                .trim()
        }
        return ""
    }

    private fun findContactByNameOrAlias(spokenTarget: String): ContactMatch? {
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) return null
        val targetNorm = normalizeText(spokenTarget)
        if (targetNorm.isBlank()) return null
        val expandedTerms = aliasGroupForTerm(targetNorm)

        val resolver = contentResolver
        val cursor = resolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            null,
            null,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
        ) ?: return null

        var bestMatch: ContactMatch? = null
        var bestScore = -1

        cursor.use {
            val nameIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (it.moveToNext()) {
                val rawName = if (nameIdx >= 0) it.getString(nameIdx).orEmpty() else ""
                val rawNumber = if (numIdx >= 0) it.getString(numIdx).orEmpty() else ""
                val digits = rawNumber.replace(Regex("[^0-9+]"), "")
                if (rawName.isBlank() || digits.isBlank()) continue

                val contactNorm = normalizeText(rawName)
                var score = 0
                if (contactNorm == targetNorm) score += 100
                if (contactNorm.contains(targetNorm)) score += 60
                for (term in expandedTerms) {
                    if (term.isBlank()) continue
                    if (contactNorm == term) score += 90
                    else if (Regex("\\b${Regex.escape(term)}\\b").containsMatchIn(contactNorm)) score += 75
                    else if (contactNorm.contains(term)) score += 45
                }

                if (score > bestScore) {
                    bestScore = score
                    bestMatch = ContactMatch(rawName, digits)
                }
            }
        }
        return if (bestScore > 0) bestMatch else null
    }

    private fun executeWhatsAppCall(displayName: String, phoneDigits: String, isVideoCall: Boolean, greetingPrefix: String) {
        val cleanPhone = phoneDigits.replace(Regex("[^0-9]"), "")
        if (cleanPhone.isBlank()) {
            speakAndShow("${greetingPrefix}O contato $displayName não possui telefone válido.")
            return
        }
        val formattedPhone = if (cleanPhone.length <= 11 && !cleanPhone.startsWith("55")) "55$cleanPhone" else cleanPhone
        val tipoTexto = if (isVideoCall) "ligação de vídeo" else "ligação"

        if (!isAccessibilityServiceEnabled()) {
            MaxAccessibilityService.clearAction()
            speakAndShow("${greetingPrefix}Ative o serviço de acessibilidade do Max para ele tocar nos botões automaticamente.")
            openAccessibilitySettings()
            return
        }

        MaxAccessibilityService.armAction(
            if (isVideoCall) MaxAccessibilityService.PendingAction.WHATSAPP_VIDEO_CALL
            else MaxAccessibilityService.PendingAction.WHATSAPP_CALL
        )

        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                data = Uri.parse("https://api.whatsapp.com/send?phone=$formattedPhone")
                setPackage("com.whatsapp")
            }
            if (intent.resolveActivity(packageManager) != null) {
                speakAndShow("${greetingPrefix}Iniciando $tipoTexto no WhatsApp com $displayName.")
                startActivity(intent)
            } else {
                val fallback = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$formattedPhone"))
                speakAndShow("${greetingPrefix}Abrindo conversa com $displayName.")
                startActivity(fallback)
            }
        } catch (_: Exception) {
            MaxAccessibilityService.clearAction()
            speakAndShow("${greetingPrefix}Não consegui abrir a $tipoTexto no WhatsApp.")
        }
    }

    private fun executeWhatsAppMessage(targetName: String, phoneDigits: String, message: String, greetingPrefix: String) {
        val cleanPhone = phoneDigits.replace(Regex("[^0-9]"), "")
        val encodedMsg = URLEncoder.encode(message, "UTF-8")

        if (!isAccessibilityServiceEnabled()) {
            MaxAccessibilityService.clearAction()
            speakAndShow("${greetingPrefix}Ative o serviço de acessibilidade do Max para ele enviar automaticamente.")
            openAccessibilitySettings()
            return
        }

        MaxAccessibilityService.armAction(MaxAccessibilityService.PendingAction.WHATSAPP_SEND)

        try {
            val uri = if (cleanPhone.isNotBlank()) {
                val formatted = if (cleanPhone.length <= 11 && !cleanPhone.startsWith("55")) "55$cleanPhone" else cleanPhone
                Uri.parse("https://api.whatsapp.com/send?phone=$formatted&text=$encodedMsg")
            } else {
                Uri.parse("https://api.whatsapp.com/send?text=$encodedMsg")
            }
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage("com.whatsapp")
            }
            if (intent.resolveActivity(packageManager) != null) {
                speakAndShow("${greetingPrefix}Enviando mensagem no WhatsApp${if (targetName.isNotBlank()) " para $targetName" else ""}.")
                startActivity(intent)
            } else {
                MaxAccessibilityService.clearAction()
                val fallback = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, message)
                }
                startActivity(Intent.createChooser(fallback, "Enviar mensagem"))
            }
        } catch (_: Exception) {
            MaxAccessibilityService.clearAction()
            speakAndShow("${greetingPrefix}Não consegui enviar a mensagem agora.")
        }
    }

    private fun openWhatsAppApp(greetingPrefix: String) {
        val launchIntent = packageManager.getLaunchIntentForPackage("com.whatsapp")
            ?: packageManager.getLaunchIntentForPackage("com.whatsapp.w4b")
        if (launchIntent != null) {
            speakAndShow("${greetingPrefix}Abrindo o WhatsApp.")
            startActivity(launchIntent)
        } else {
            speakAndShow("${greetingPrefix}Não encontrei o WhatsApp instalado.")
        }
    }

    // --- E-mail ---

    private fun openEmailApp(greetingPrefix: String) {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:")
        }
        if (intent.resolveActivity(packageManager) != null) {
            speakAndShow("${greetingPrefix}Abrindo seu aplicativo de e-mail.")
            startActivity(intent)
        } else {
            speakAndShow("${greetingPrefix}Não encontrei aplicativo de e-mail configurado.")
        }
    }

    private fun executeEmailIntent(to: String, subject: String, body: String, greetingPrefix: String) {
        if (isAccessibilityServiceEnabled()) {
            MaxAccessibilityService.armAction(MaxAccessibilityService.PendingAction.EMAIL_SEND)
        }
        val uriString = if (to.contains("@")) "mailto:${Uri.encode(to)}" else "mailto:"
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse(uriString)
            if (to.contains("@")) putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
            if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
            if (body.isNotBlank()) putExtra(Intent.EXTRA_TEXT, body)
        }
        if (intent.resolveActivity(packageManager) != null) {
            speakAndShow("${greetingPrefix}Enviando e-mail.")
            startActivity(intent)
        } else {
            MaxAccessibilityService.clearAction()
            val fallback = Intent(Intent.ACTION_SEND).apply {
                type = "message/rfc822"
                if (to.contains("@")) putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
                if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
                if (body.isNotBlank()) putExtra(Intent.EXTRA_TEXT, body)
            }
            startActivity(Intent.createChooser(fallback, "Enviar e-mail"))
        }
    }

    // --- Calculadora e Cálculos ---

    private fun openCalculatorApp(greetingPrefix: String) {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_APP_CALCULATOR)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(packageManager) != null) {
            speakAndShow("${greetingPrefix}Abrindo a calculadora.")
            startActivity(intent)
        } else {
            speakAndShow("${greetingPrefix}Não encontrei o aplicativo de calculadora.")
        }
    }

    private fun tryEvaluateMathExpression(normText: String): String? {
        val hasMathWord = normText.contains("quanto e ") ||
            normText.contains("quanto é ") ||
            normText.contains("calcula ") ||
            normText.contains("calcule ") ||
            normText.contains(" mais ") ||
            normText.contains(" menos ") ||
            normText.contains(" vezes ") ||
            normText.contains(" dividido ") ||
            normText.contains(" divididos ") ||
            Regex("[0-9]+\\s*[+\\-*/xX]\\s*[0-9]+").containsMatchIn(normText)

        if (!hasMathWord) return null

        val expr = normText
            .replace(Regex("\\b(quanto e|quanto é|calcula|calcule|o resultado de|de)\\b"), " ")
            .replace(" mais ", " + ")
            .replace(" somado com ", " + ")
            .replace(" menos ", " - ")
            .replace(" vezes ", " * ")
            .replace(" por ", " * ")
            .replace(" dividido por ", " / ")
            .replace(" divididos por ", " / ")
            .replace(" dividido ", " / ")
            .replace(" x ", " * ")
            .replace(',', '.')
            .trim()

        val tokens = expr.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.size < 3) return null

        return try {
            var acc = tokens[0].toDouble()
            var i = 1
            while (i + 1 < tokens.size) {
                val op = tokens[i]
                val nextVal = tokens[i + 1].toDouble()
                acc = when (op) {
                    "+" -> acc + nextVal
                    "-" -> acc - nextVal
                    "*" -> acc * nextVal
                    "/" -> if (nextVal == 0.0) return "indefinido, pois não é possível dividir por zero" else acc / nextVal
                    else -> return null
                }
                i += 2
            }
            if (acc % 1.0 == 0.0) acc.toLong().toString() else String.format(ptBrLocale, "%.2f", acc)
        } catch (_: Exception) {
            null
        }
    }

    // --- Despertador ---

    private fun extractTimeFromText(normText: String): Pair<Int, Int>? {
        val hmMatch = Regex("\\b([01]?\\d|2[0-3])\\s*(?:h|horas|hora|:|e)\\s*([0-5]?\\d)?\\b").find(normText)
        if (hmMatch != null) {
            val hour = hmMatch.groupValues[1].toIntOrNull() ?: return null
            val minute = hmMatch.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }?.toIntOrNull() ?: 0
            return Pair(hour, minute)
        }
        val asMatch = Regex("\\bas\\s+([01]?\\d|2[0-3])\\b").find(normText)
        if (asMatch != null) {
            val hour = asMatch.groupValues[1].toIntOrNull() ?: return null
            return Pair(hour, 0)
        }
        return null
    }

    private fun extractAlarmLabel(normText: String): String {
        val afterPara = normText.substringAfter(" para ", "")
        return if (afterPara.isNotBlank() && !afterPara.contains("hora")) afterPara.trim() else "Max"
    }

    private fun setAlarmIntent(hour: Int, minute: Int, label: String, greetingPrefix: String) {
        try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            }
            if (intent.resolveActivity(packageManager) != null) {
                val horaStr = String.format(ptBrLocale, "%02d:%02d", hour, minute)
                speakAndShow("${greetingPrefix}Colocando o despertador para $horaStr.")
                startActivity(intent)
            } else {
                speakAndShow("${greetingPrefix}Não encontrei o aplicativo de despertador.")
            }
        } catch (_: Exception) {
            speakAndShow("${greetingPrefix}Não consegui definir o despertador.")
        }
    }

    private fun dismissAlarmIntent(greetingPrefix: String) {
        try {
            val intent = Intent(AlarmClock.ACTION_DISMISS_ALARM)
            if (intent.resolveActivity(packageManager) != null) {
                speakAndShow("${greetingPrefix}Cancelando o despertador.")
                startActivity(intent)
            } else {
                openAlarmsApp(greetingPrefix)
            }
        } catch (_: Exception) {
            openAlarmsApp(greetingPrefix)
        }
    }

    private fun openAlarmsApp(greetingPrefix: String) {
        val intent = Intent(AlarmClock.ACTION_SHOW_ALARMS)
        if (intent.resolveActivity(packageManager) != null) {
            speakAndShow("${greetingPrefix}Abrindo o despertador.")
            startActivity(intent)
        } else {
            speakAndShow("${greetingPrefix}Não encontrei o aplicativo de relógio.")
        }
    }

    // --- Internet / Navegador ---

    private fun openBrowserApp(greetingPrefix: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))
        if (intent.resolveActivity(packageManager) != null) {
            speakAndShow("${greetingPrefix}Abrindo a internet.")
            startActivity(intent)
        } else {
            speakAndShow("${greetingPrefix}Não encontrei um navegador disponível.")
        }
    }

    private fun searchWebIntent(query: String, greetingPrefix: String) {
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$encoded"))
            if (intent.resolveActivity(packageManager) != null) {
                speakAndShow("${greetingPrefix}Pesquisando $query na internet.")
                startActivity(intent)
            } else {
                speakAndShow("${greetingPrefix}Não consegui abrir a pesquisa na internet.")
            }
        } catch (_: Exception) {
            speakAndShow("${greetingPrefix}Erro ao iniciar a pesquisa.")
        }
    }

    // --- Localização & Clima ---

    private fun getBestDeviceLocation(): Location? {
        val hasFine = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        val hasCoarse = hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (!hasFine && !hasCoarse) return null

        val locationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOfNotNull(
            if (hasFine) LocationManager.GPS_PROVIDER else null,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )

        var best: Location? = null
        for (provider in providers) {
            try {
                if (locationManager.isProviderEnabled(provider)) {
                    val loc = locationManager.getLastKnownLocation(provider)
                    if (loc != null && (best == null || loc.accuracy < best.accuracy)) {
                        best = loc
                    }
                }
            } catch (_: Exception) {
            }
        }
        return best
    }

    private fun resolveCityLabel(lat: Double, lon: Double): String {
        return try {
            @Suppress("DEPRECATION")
            val geocoder = Geocoder(this, ptBrLocale)
            @Suppress("DEPRECATION")
            val addresses = geocoder.getFromLocation(lat, lon, 1)
            val first = addresses?.firstOrNull()
            first?.subAdminArea ?: first?.locality ?: first?.adminArea ?: "sua localização"
        } catch (_: Exception) {
            "sua localização"
        }
    }

    private fun fetchCurrentLocationName(greetingPrefix: String) {
        ensurePermission(
            Manifest.permission.ACCESS_FINE_LOCATION,
            onGranted = {
                markBusy()
                stopListeningOnly()
                tvStatus.text = "Buscando localização..."
                Thread {
                    val loc = getBestDeviceLocation()
                    val msg = if (loc != null) {
                        val city = resolveCityLabel(loc.latitude, loc.longitude)
                        "${greetingPrefix}Você está em $city."
                    } else {
                        "${greetingPrefix}Não consegui ler sua localização agora; veja se o GPS está ligado."
                    }
                    runOnUiThread {
                        releaseBusyState()
                        speakAndShow(msg)
                    }
                }.start()
            },
            onDeniedMessage = "${greetingPrefix}Preciso da permissão de localização para saber onde você está."
        )
    }

    private fun fetchCurrentWeather(greetingPrefix: String) {
        ensurePermission(
            Manifest.permission.ACCESS_FINE_LOCATION,
            onGranted = {
                markBusy()
                stopListeningOnly()
                tvStatus.text = "Consultando clima..."
                Thread {
                    try {
                        val loc = getBestDeviceLocation()
                        if (loc == null) {
                            runOnUiThread {
                                releaseBusyState()
                                speakAndShow("${greetingPrefix}Não consegui ler o GPS agora; veja se a localização está ativada.")
                            }
                            return@Thread
                        }

                        val city = resolveCityLabel(loc.latitude, loc.longitude)
                        val endpoint =
                            "https://api.open-meteo.com/v1/forecast?latitude=${loc.latitude}&longitude=${loc.longitude}&current=temperature_2m,weather_code&timezone=auto"
                        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                            requestMethod = "GET"
                            connectTimeout = 8000
                            readTimeout = 10000
                        }
                        val code = conn.responseCode
                        val body = BufferedReader(InputStreamReader(conn.inputStream, "UTF-8")).use { it.readText() }
                        conn.disconnect()

                        if (code !in 200..299) {
                            runOnUiThread {
                                releaseBusyState()
                                speakAndShow("${greetingPrefix}Não consegui consultar o clima agora.")
                            }
                            return@Thread
                        }

                        val currentObj = JSONObject(body).optJSONObject("current")
                        val temp = currentObj?.optDouble("temperature_2m", Double.NaN) ?: Double.NaN
                        val weatherCode = currentObj?.optInt("weather_code", -1) ?: -1
                        val conditionText = describeWeatherCode(weatherCode)

                        val msg = if (!temp.isNaN()) {
                            val tempRounded = temp.roundToInt()
                            "${greetingPrefix}Em $city está fazendo $tempRounded graus e $conditionText."
                        } else {
                            "${greetingPrefix}Não consegui ler a temperatura em $city agora."
                        }

                        runOnUiThread {
                            releaseBusyState()
                            speakAndShow(msg)
                        }
                    } catch (_: Exception) {
                        runOnUiThread {
                            releaseBusyState()
                            speakAndShow("${greetingPrefix}Tive um problema para buscar o clima agora.")
                        }
                    }
                }.start()
            },
            onDeniedMessage = "${greetingPrefix}Preciso da permissão de localização para consultar o clima da sua cidade."
        )
    }

    private fun describeWeatherCode(code: Int): String {
        return when (code) {
            0 -> "com tempo limpo"
            1, 2 -> "com poucas nuvens"
            3 -> "nublado"
            45, 48 -> "com névoa"
            51, 53, 55, 56, 57 -> "garoando"
            61, 63, 65, 66, 67, 80, 81, 82 -> "chovendo"
            71, 73, 75, 77, 85, 86 -> "com neve"
            95, 96, 99 -> "com trovoadas"
            else -> "com tempo instável"
        }
    }

    // --- Gemini ---

    private fun queryGemini(apiKey: String, prompt: String, greetingPrefix: String) {
        Thread {
            try {
                val url = URL(
                    "https://generativelanguage.googleapis.com/v1beta/models/$geminiModel:generateContent?key=$apiKey"
                )
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    doOutput = true
                    connectTimeout = 8000
                    readTimeout = 15000
                }

                val savedNote = getSavedPreferencesNote()
                val fullInstruction = if (savedNote.isNotBlank()) {
                    "$maxSystemInstruction\nAnotação salva do usuário: $savedNote"
                } else {
                    maxSystemInstruction
                }

                val bodyJson = JSONObject().apply {
                    put("systemInstruction", JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().apply {
                                put("text", fullInstruction)
                            })
                        })
                    })
                    put("contents", JSONArray().apply {
                        put(JSONArray().let { arr ->
                            arr.put(JSONObject().apply {
                                put("parts", JSONArray().apply {
                                    put(JSONObject().apply {
                                        put("text", prompt)
                                    })
                                })
                            })
                        })
                    })
                }

                OutputStreamWriter(conn.outputStream, "UTF-8").use { writer ->
                    writer.write(bodyJson.toString())
                    writer.flush()
                }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val responseText = BufferedReader(InputStreamReader(stream, "UTF-8")).use { it.readText() }
                conn.disconnect()

                if (code !in 200..299) {
                    runOnUiThread {
                        releaseBusyState()
                        speakAndShow("${greetingPrefix}Não consegui responder agora.")
                    }
                    return@Thread
                }

                val json = JSONObject(responseText)
                val answer = json
                    .optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text")
                    .orEmpty()
                    .replace(Regex("[*#_`]+"), "")
                    .trim()

                val finalText = if (answer.isNotBlank()) "$greetingPrefix$answer" else "${greetingPrefix}Não entendi direito, pode repetir?"

                runOnUiThread {
                    releaseBusyState()
                    speakAndShow(finalText)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    releaseBusyState()
                    speakAndShow("${greetingPrefix}Sem conexão no momento, tente de novo em instantes.")
                }
            }
        }.start()
    }

    private fun speakAndShow(text: String) {
        tvStatus.text = text
        if (isTtsReady) {
            selectBrazilianFemaleVoice()
            isSpeaking = true
            stopListeningOnly()
            val res = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "max_utterance")
            if (res != TextToSpeech.SUCCESS) {
                isSpeaking = false
                if (isListeningEnabled && isAwakeSession && !isBusyRequest) {
                    scheduleNextListen(220L)
                }
            }
        } else if (isListeningEnabled && isAwakeSession && !isBusyRequest) {
            scheduleNextListen(220L)
        }
    }

    override fun onPause() {
        super.onPause()
        stopListeningOnly()
        rotateOuterAnimator?.pause()
        rotateInnerAnimator?.pause()
        pulseAnimator?.pause()
    }

    override fun onResume() {
        super.onResume()
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.postDelayed(watchdogRunnable, 2000L)
        if (isListeningEnabled && isAwakeSession) {
            setSleepModeVisual(false)
            MaxBackgroundService.start(this)
            if (!isSpeaking && !isBusyRequest) {
                recreateSpeechRecognizer()
                scheduleNextListen(220L)
            }
        } else if (!isAwakeSession) {
            setSleepModeVisual(true)
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        rotateOuterAnimator?.cancel()
        rotateInnerAnimator?.cancel()
        pulseAnimator?.cancel()
        stopListeningOnly()
        MaxBackgroundService.stop(this)
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}
