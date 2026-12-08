package com.max.app

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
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
import androidx.activity.result.contract.ActivityResultContracts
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
import java.text.Normalizer
import java.text.SimpleDateFormat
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

    private val mainHandler = Handler(Looper.getMainLooper())
    private val requestPermissionsCode = 101

    private val prefsName = "max_prefs"
    private val keyGeminiApi = "gemini_api_key"
    private val keyPreferencesNotes = "user_preferences_notes"
    private val geminiModel = "gemini-2.5-flash-lite"
    private val ptBrLocale = Locale("pt", "BR")
    private val enGbLocale = Locale("en", "GB")

    private val maxSystemInstruction = """
        Você é o Max, um assistente de inteligência artificial com postura de mordomo digital futurista: adulto, sofisticado, educado, confiante, tecnológico e levemente irônico na medida certa.
        Fale em português do Brasil com naturalidade absoluta, dicção limpa, ritmo moderado e elegância serena, evitando exageros, teatralidade ou tom robótico.
        Regras:
        1. Nunca use markdown, asteriscos, listas, tópicos ou emojis.
        2. Mantenha respostas curtas (1 a 2 frases bem construídas), ideais para leitura em voz alta.
        3. Seja preciso e confiante; quando um pedido exigir algo fora do escopo ou dado ao vivo indisponível, responda com elegância e leveza, sem inventar.
    """.trimIndent()

    private val cameraCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        releaseBusyState()
        if (result.resultCode == Activity.RESULT_OK) {
            val photoBitmap = result.data?.extras?.get("data") as? Bitmap
            if (photoBitmap != null) {
                speakAndShow("Captura concluída com êxito.")
            } else {
                speakAndShow("Registro fotográfico salvo.")
            }
        } else {
            speakAndShow("Captura cancelada.")
        }
    }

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
                speakAndShow("Chave armazenada.")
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

    private fun requiredCorePermissions(): Array<String> {
        return arrayOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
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
            tvStatus.text = "À disposição..."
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

    private fun putMaxToSleep(speakConfirmation: Boolean = true) {
        isAwakeSession = false
        isListeningEnabled = false
        releaseBusyState()
        stopListeningOnly()
        MaxBackgroundService.stop(this)
        setSleepModeVisual(true)
        if (speakConfirmation) {
            speakAndShow("Como desejar. Entrando em repouso.")
        } else {
            tvStatus.text = "Em repouso. Diga \"Acorda, Max\" ou toque no portal."
        }
    }

    private fun wakeMaxUp(speakConfirmation: Boolean = true, initialGreeting: String = "") {
        isListeningEnabled = true
        isAwakeSession = true
        releaseBusyState()
        consecutiveErrors = 0
        MaxBackgroundService.start(this)
        setSleepModeVisual(false)
        recreateSpeechRecognizer()
        if (speakConfirmation) {
            val msg = if (initialGreeting.isNotBlank()) {
                "${initialGreeting}À seu dispor."
            } else {
                "À seu dispor."
            }
            speakAndShow(msg)
        } else {
            tvStatus.text = "À disposição..."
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
            selectSophisticatedVoice(preferBritishWhenEnglish = false)
            // Ritmo moderado e timbre levemente grave para dicção calma e sofisticada
            tts?.setSpeechRate(0.92f)
            tts?.setPitch(0.82f)
            isTtsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isSpeaking = true
                    stopListeningOnly()
                }

                override fun onDone(utteranceId: String?) {
                    isSpeaking = false
                    if (isListeningEnabled && isAwakeSession && !isBusyRequest) {
                        runOnUiThread { tvStatus.text = "À disposição..." }
                        scheduleNextListen(220L)
                    } else if (!isAwakeSession) {
                        runOnUiThread { tvStatus.text = "Em repouso. Diga \"Acorda, Max\" ou toque no portal." }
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

    private fun scoreVoice(voice: Voice, targetLang: String, preferGb: Boolean): Int {
        val locale = voice.locale ?: return -100
        if (!locale.language.equals(targetLang, ignoreCase = true)) return -100

        val name = voice.name.lowercase(Locale.ROOT)
        var score = 0
        if (preferGb && locale.country.equals("GB", ignoreCase = true)) score += 30
        if (!preferGb && locale.country.equals("BR", ignoreCase = true)) score += 25
        if (name.contains("male") || name.contains("masculina") || name.contains("gb-x-gbb") || name.contains("gb-x-gbd")) score += 15
        if (name.contains("network") || name.contains("neural") || name.contains("wavenet")) score += 10
        if (!voice.isNetworkConnectionRequired) score += 6
        if (voice.quality >= Voice.QUALITY_HIGH) score += 8
        return score
    }

    private fun selectSophisticatedVoice(preferBritishWhenEnglish: Boolean) {
        try {
            val voices = tts?.voices ?: return
            if (preferBritishWhenEnglish) {
                val gbVoice = voices.maxByOrNull { scoreVoice(it, "en", preferGb = true) }
                if (gbVoice != null && scoreVoice(gbVoice, "en", preferGb = true) > 0) {
                    tts?.language = enGbLocale
                    tts?.voice = gbVoice
                    return
                }
            }

            tts?.language = ptBrLocale
            val ptVoice = voices.maxByOrNull { scoreVoice(it, "pt", preferGb = false) }
            if (ptVoice != null && scoreVoice(ptVoice, "pt", preferGb = false) > 0) {
                tts?.voice = ptVoice
            }
        } catch (_: Exception) {
        }
    }

    private fun applyVoiceProfileForText(text: String) {
        val normalized = normalizeText(text)
        val looksEnglish = normalized.split(Regex("\\s+")).any { word ->
            word in setOf("hello", "sir", "please", "thank", "weather", "camera", "system", "online", "ready")
        }
        selectSophisticatedVoice(preferBritishWhenEnglish = looksEnglish)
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
            val greetingPrefix = when {
                normalized.contains("bom dia") -> "Bom dia. "
                normalized.contains("boa tarde") -> "Boa tarde. "
                normalized.contains("boa noite") -> "Boa noite. "
                else -> ""
            }
            val afterWake = spokenText
                .replace(Regex("(?iu).*?(acorda|acordar)[,\\s]+(max|macks|maks)"), "")
                .trim(',', ' ', '.', '?', '!')

            if (afterWake.isBlank()) {
                wakeMaxUp(speakConfirmation = true, initialGreeting = greetingPrefix)
                return
            }

            wakeMaxUp(speakConfirmation = false)
            processActiveCommand(afterWake, greetingPrefix)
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
                "${greetingPrefix}Em que posso lhe ser útil?"
            } else {
                "Estou ouvindo."
            }
            speakAndShow(reply)
            return
        }

        processActiveCommand(cleanedCommand, greetingPrefix)
    }

    private fun processActiveCommand(commandOnly: String, greetingPrefix: String) {
        if (handleLocalCommand(commandOnly, greetingPrefix)) {
            return
        }

        val apiKey = getSavedApiKey()
        if (apiKey.isBlank()) {
            speakAndShow("${greetingPrefix}Configure sua chave da API na engrenagem superior para consultas avançadas.")
            return
        }

        markBusy()
        stopListeningOnly()
        tvStatus.text = "Processando..."
        queryGemini(apiKey, commandOnly, greetingPrefix)
    }

    private fun openCameraWithFacing(useFront: Boolean, greetingPrefix: String) {
        ensurePermission(
            Manifest.permission.CAMERA,
            onGranted = {
                val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                    if (useFront) {
                        putExtra("android.intent.extras.CAMERA_FACING", CameraCharacteristics.LENS_FACING_FRONT)
                        putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
                        putExtra("android.service.quicksettings.extra.QS_TILE_CAMERA_LENS", "front")
                    } else {
                        putExtra("android.intent.extras.CAMERA_FACING", CameraCharacteristics.LENS_FACING_BACK)
                        putExtra("android.intent.extra.USE_FRONT_CAMERA", false)
                    }
                }

                if (intent.resolveActivity(packageManager) != null) {
                    markBusy()
                    stopListeningOnly()
                    val statusMsg = if (useFront) {
                        "${greetingPrefix}Acionando a câmera frontal."
                    } else {
                        "${greetingPrefix}Acionando a câmera."
                    }
                    speakAndShow(statusMsg)
                    mainHandler.postDelayed({
                        try {
                            cameraCaptureLauncher.launch(intent)
                        } catch (_: Exception) {
                            releaseBusyState()
                            speakAndShow("Não foi possível iniciar a câmera neste instante.")
                        }
                    }, 350L)
                } else {
                    speakAndShow("${greetingPrefix}Nenhum aplicativo de câmera compatível foi encontrado.")
                }
            },
            onDeniedMessage = "${greetingPrefix}Preciso da permissão de câmera para prosseguir."
        )
    }

    private fun handleLocalCommand(command: String, greetingPrefix: String): Boolean {
        val cmdLower = normalizeText(command)

        if (cmdLower.contains("que horas") || cmdLower == "horas" || cmdLower == "hora") {
            val horaFormatada = SimpleDateFormat("HH:mm", ptBrLocale).format(Date())
            speakAndShow("${greetingPrefix}São $horaFormatada.")
            return true
        }

        if (cmdLower.contains("que dia") || cmdLower.contains("data de hoje") || cmdLower == "data") {
            val dataFormatada = SimpleDateFormat("dd 'de' MMMM 'de' yyyy", ptBrLocale).format(Date())
            speakAndShow("${greetingPrefix}Hoje é $dataFormatada.")
            return true
        }

        if (cmdLower.contains("clima") || cmdLower.contains("tempo agora") || cmdLower.contains("previsao do tempo") || cmdLower.contains("temperatura")) {
            fetchCurrentWeather(greetingPrefix)
            return true
        }

        if (cmdLower.contains("onde estou") || cmdLower.contains("minha localizacao") || cmdLower.contains("meu local")) {
            fetchCurrentLocationName(greetingPrefix)
            return true
        }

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
            openCameraWithFacing(useFront = wantsFrontCamera, greetingPrefix = greetingPrefix)
            return true
        }

        if (cmdLower.startsWith("lembre que ") || cmdLower.startsWith("anote que ")) {
            val note = command.substringAfter("que ", "").trim()
            if (note.isNotBlank()) {
                savePreferencesNote(note)
                speakAndShow("${greetingPrefix}Anotado com precisão: $note.")
                return true
            }
        }

        if (cmdLower.contains("o que voce anotou") || cmdLower.contains("minha anotacao")) {
            val saved = getSavedPreferencesNote()
            val msg = if (saved.isNotBlank()) "Registro atual: $saved." else "Não há nenhuma anotação arquivada."
            speakAndShow("${greetingPrefix}$msg")
            return true
        }

        if (cmdLower.contains("apagar anotacao") || cmdLower.contains("limpar anotacao")) {
            savePreferencesNote("")
            speakAndShow("${greetingPrefix}Anotação descartada.")
            return true
        }

        return false
    }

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
                tvStatus.text = "Localizando..."
                Thread {
                    val loc = getBestDeviceLocation()
                    val msg = if (loc != null) {
                        val city = resolveCityLabel(loc.latitude, loc.longitude)
                        "${greetingPrefix}Coordenadas confirmadas em $city."
                    } else {
                        "${greetingPrefix}Não obtive leitura do GPS; verifique se a localização está ativa."
                    }
                    runOnUiThread {
                        releaseBusyState()
                        speakAndShow(msg)
                    }
                }.start()
            },
            onDeniedMessage = "${greetingPrefix}Preciso da permissão de localização para verificar sua posição."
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
                                speakAndShow("${greetingPrefix}Sem leitura de GPS no momento; verifique se a localização está ativada.")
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
                                speakAndShow("${greetingPrefix}Falha ao consultar dados meteorológicos agora.")
                            }
                            return@Thread
                        }

                        val currentObj = JSONObject(body).optJSONObject("current")
                        val temp = currentObj?.optDouble("temperature_2m", Double.NaN) ?: Double.NaN
                        val weatherCode = currentObj?.optInt("weather_code", -1) ?: -1
                        val conditionText = describeWeatherCode(weatherCode)

                        val msg = if (!temp.isNaN()) {
                            val tempRounded = temp.roundToInt()
                            "${greetingPrefix}Em $city, $tempRounded graus, $conditionText."
                        } else {
                            "${greetingPrefix}Temperatura indisponível para $city no momento."
                        }

                        runOnUiThread {
                            releaseBusyState()
                            speakAndShow(msg)
                        }
                    } catch (_: Exception) {
                        runOnUiThread {
                            releaseBusyState()
                            speakAndShow("${greetingPrefix}Não consegui obter o clima agora.")
                        }
                    }
                }.start()
            },
            onDeniedMessage = "${greetingPrefix}Preciso da permissão de localização para consultar o clima local."
        )
    }

    private fun describeWeatherCode(code: Int): String {
        return when (code) {
            0 -> "céu limpo"
            1, 2 -> "poucas nuvens"
            3 -> "céu encoberto"
            45, 48 -> "neblina"
            51, 53, 55, 56, 57 -> "garoa"
            61, 63, 65, 66, 67, 80, 81, 82 -> "chuva"
            71, 73, 75, 77, 85, 86 -> "neve"
            95, 96, 99 -> "atividade de tempestade"
            else -> "condições variáveis"
        }
    }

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
                        put(JSONObject().apply {
                            put("parts", JSONArray().apply {
                                put(JSONObject().apply {
                                    put("text", prompt)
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
                        speakAndShow("${greetingPrefix}Falha na comunicação com o serviço.")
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

                val finalText = if (answer.isNotBlank()) "$greetingPrefix$answer" else "${greetingPrefix}Não obtive retorno claro; pode reformular?"

                runOnUiThread {
                    releaseBusyState()
                    speakAndShow(finalText)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    releaseBusyState()
                    speakAndShow("${greetingPrefix}Conexão indisponível no momento.")
                }
            }
        }.start()
    }

    private fun speakAndShow(text: String) {
        tvStatus.text = text
        if (isTtsReady) {
            applyVoiceProfileForText(text)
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
