package com.max.app

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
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
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    private var isRecognizing = false
    private var isBusyRequest = false
    private var handledCurrentUtterance = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val requestRecordAudioCode = 101

    private val prefsName = "max_prefs"
    private val keyGeminiApi = "gemini_api_key"
    private val keyPreferencesNotes = "user_preferences_notes"
    private val geminiModel = "gemini-3.5-flash-lite"
    private val ptBrLocale = Locale("pt", "BR")

    private val maxSystemInstruction = """
        Você é o Max, um assistente pessoal inteligente em português do Brasil.
        Diretrizes:
        1. Seja natural, objetivo e direto; evite repetir informações ou usar markdown, asteriscos ou emojis.
        2. Nunca invente respostas para esconder limitações; admita claramente quando não souber ou quando uma ação exigir recurso externo ao app.
        3. Ajude a organizar ideias, responder perguntas e resolver problemas em etapas claras quando necessário.
        4. Mantenha respostas curtas (em geral 1 a 3 frases), adequadas para leitura por voz.
    """.trimIndent()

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

        checkAudioPermissionAndStart()
        if (isListeningEnabled) {
            MaxBackgroundService.start(this)
        }
    }

    private fun interruptSpeechAndResume() {
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        isSpeaking = false
        if (isListeningEnabled && !isBusyRequest) {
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

    private fun toggleListeningState() {
        if (isListeningEnabled) {
            isListeningEnabled = false
            btnToggleListen.text = "Retomar escuta"
            stopContinuousListening()
            MaxBackgroundService.stop(this)
            rotateOuterAnimator?.pause()
            rotateInnerAnimator?.pause()
            pulseAnimator?.pause()
            viewOrb.alpha = 0.25f
            ringOuter.alpha = 0.3f
            ringInner.alpha = 0.25f
            tvStatus.text = "Escuta pausada (toque no portal para ativar)"
        } else {
            isListeningEnabled = true
            btnToggleListen.text = "Pausar escuta"
            viewOrb.alpha = 1.0f
            ringOuter.alpha = 1.0f
            ringInner.alpha = 0.75f
            rotateOuterAnimator?.resume()
            rotateInnerAnimator?.resume()
            pulseAnimator?.resume()
            MaxBackgroundService.start(this)
            tvStatus.text = "Ouvindo..."
            scheduleNextListen(180L)
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(ptBrLocale)
            tts?.setSpeechRate(1.08f)
            isTtsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isSpeaking = true
                    stopContinuousListening()
                }

                override fun onDone(utteranceId: String?) {
                    isSpeaking = false
                    if (isListeningEnabled && !isBusyRequest) {
                        runOnUiThread { tvStatus.text = "Ouvindo..." }
                        scheduleNextListen(250L)
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    isSpeaking = false
                    if (isListeningEnabled && !isBusyRequest) {
                        scheduleNextListen(350L)
                    }
                }
            })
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

    private fun checkAudioPermissionAndStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                requestRecordAudioCode
            )
        } else {
            initSpeechRecognizer()
            scheduleNextListen(250L)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == requestRecordAudioCode) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                initSpeechRecognizer()
                scheduleNextListen(250L)
            } else {
                isListeningEnabled = false
                btnToggleListen.text = "Retomar escuta"
                MaxBackgroundService.stop(this)
                tvStatus.text = "Permissão de microfone negada."
            }
        }
    }

    private fun initSpeechRecognizer() {
        if (speechRecognizer != null) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            tvStatus.text = "Reconhecimento de voz indisponível."
            return
        }

        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isRecognizing = true
                    handledCurrentUtterance = false
                }

                override fun onBeginningOfSpeech() {}

                override fun onRmsChanged(rmsdB: Float) {
                    if (isListeningEnabled && !isSpeaking && !isBusyRequest) {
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
                    if (isListeningEnabled && !isSpeaking && !isBusyRequest && !handledCurrentUtterance) {
                        val delay = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 200L
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 800L
                            else -> 550L
                        }
                        scheduleNextListen(delay)
                    }
                }

                override fun onResults(results: Bundle?) {
                    isRecognizing = false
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
                    } else if (isListeningEnabled && !isSpeaking && !isBusyRequest) {
                        scheduleNextListen(200L)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partials = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val partialText = partials.firstOrNull()?.trim().orEmpty()
                    if (partialText.isNotBlank() && !isSpeaking && !isBusyRequest) {
                        val normalized = normalizeText(partialText)
                        if (hasWakeWord(normalized)) {
                            runOnUiThread { tvStatus.text = partialText }
                        }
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
            if (trimmed.isNotBlank() && hasWakeWord(normalizeText(trimmed))) {
                return trimmed
            }
        }
        return candidates.first().trim()
    }

    private fun normalizeText(text: String): String {
        val noAccents = Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        return noAccents.lowercase(ptBrLocale).trim()
    }

    private fun hasWakeWord(normalizedText: String): Boolean {
        return Regex("\\b(max|macks|maks)\\b").containsMatchIn(normalizedText)
    }

    private fun scheduleNextListen(delayMs: Long) {
        mainHandler.removeCallbacksAndMessages(null)
        if (!isListeningEnabled || isSpeaking || isBusyRequest) return

        mainHandler.postDelayed({
            if (!isListeningEnabled || isSpeaking || isBusyRequest || isRecognizing) return@postDelayed
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) return@postDelayed

            if (speechRecognizer == null) {
                initSpeechRecognizer()
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            }

            try {
                isRecognizing = true
                handledCurrentUtterance = false
                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                isRecognizing = false
                scheduleNextListen(700L)
            }
        }, delayMs)
    }

    private fun stopContinuousListening() {
        mainHandler.removeCallbacksAndMessages(null)
        isRecognizing = false
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
        } catch (_: Exception) {
        }
    }

    private fun handleSpokenInput(spokenText: String) {
        val normalized = normalizeText(spokenText)

        if (!hasWakeWord(normalized)) {
            if (isListeningEnabled && !isSpeaking && !isBusyRequest) {
                scheduleNextListen(180L)
            }
            return
        }

        val greetingPrefix = when {
            normalized.contains("bom dia") -> "Bom dia! "
            normalized.contains("boa tarde") -> "Boa tarde! "
            normalized.contains("boa noite") -> "Boa noite! "
            else -> ""
        }

        val commandOnly = spokenText
            .replace(Regex("(?iu)\\b(bom dia|boa tarde|boa noite),?\\s*(max|macks|maks)\\b"), "")
            .replace(Regex("(?iu)\\b(max|macks|maks)\\b"), "")
            .trim(',', ' ', '.', '?', '!')

        if (commandOnly.isBlank()) {
            val reply = if (greetingPrefix.isNotBlank()) {
                "${greetingPrefix}Como posso ajudar?"
            } else {
                "Estou ouvindo."
            }
            speakAndShow(reply)
            return
        }

        if (handleLocalCommand(commandOnly, greetingPrefix)) {
            return
        }

        val apiKey = getSavedApiKey()
        if (apiKey.isBlank()) {
            speakAndShow("${greetingPrefix}Configure sua chave da API tocando na engrenagem acima.")
            return
        }

        isBusyRequest = true
        stopContinuousListening()
        tvStatus.text = "Processando..."
        queryGemini(apiKey, commandOnly, greetingPrefix)
    }

    private fun handleLocalCommand(command: String, greetingPrefix: String): Boolean {
        val cmdLower = normalizeText(command)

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
                    "$maxSystemInstruction\nPreferência/lembrete salvo pelo usuário: $savedNote"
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
                        isBusyRequest = false
                        speakAndShow("${greetingPrefix}Não consegui concluir agora (código $code).")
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

                val finalText = if (answer.isNotBlank()) "$greetingPrefix$answer" else "${greetingPrefix}Não recebi resposta do modelo."

                runOnUiThread {
                    isBusyRequest = false
                    speakAndShow(finalText)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    isBusyRequest = false
                    speakAndShow("${greetingPrefix}Falha de conexão (${e.localizedMessage ?: "rede indisponível"}). Tente novamente.")
                }
            }
        }.start()
    }

    private fun speakAndShow(text: String) {
        tvStatus.text = text
        if (isTtsReady) {
            isSpeaking = true
            stopContinuousListening()
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "max_utterance")
        } else if (isListeningEnabled && !isBusyRequest) {
            scheduleNextListen(250L)
        }
    }

    override fun onPause() {
        super.onPause()
        stopContinuousListening()
        rotateOuterAnimator?.pause()
        rotateInnerAnimator?.pause()
        pulseAnimator?.pause()
    }

    override fun onResume() {
        super.onResume()
        if (isListeningEnabled) {
            rotateOuterAnimator?.resume()
            rotateInnerAnimator?.resume()
            pulseAnimator?.resume()
            MaxBackgroundService.start(this)
            if (!isSpeaking && !isBusyRequest) {
                scheduleNextListen(250L)
            }
        }
    }

    override fun onDestroy() {
        rotateOuterAnimator?.cancel()
        rotateInnerAnimator?.cancel()
        pulseAnimator?.cancel()
        stopContinuousListening()
        MaxBackgroundService.stop(this)
        speechRecognizer?.destroy()
        speechRecognizer = null
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
