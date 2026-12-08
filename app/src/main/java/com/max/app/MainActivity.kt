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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var tvStatus: TextView
    private lateinit var viewOrb: View
    private lateinit var btnSettings: TextView
    private lateinit var panelSettings: LinearLayout
    private lateinit var btnToggleListen: Button
    private var etApiKey: EditText? = null
    private var btnSaveKey: Button? = null

    private var idleAnimator: ObjectAnimator? = null
    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var isSpeaking = false

    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningEnabled = true
    private var isRecognizing = false
    private var isBusyRequest = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val requestRecordAudioCode = 101

    private val prefsName = "max_prefs"
    private val keyGeminiApi = "gemini_api_key"
    private val geminiModel = "gemini-3.5-flash-lite"
    private val ptBrLocale = Locale("pt", "BR")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        viewOrb = findViewById(R.id.viewOrb)
        btnSettings = findViewById(R.id.btnSettings)
        panelSettings = findViewById(R.id.panelSettings)
        btnToggleListen = findViewById(R.id.btnToggleListen)
        etApiKey = findViewById(R.id.etApiKey)
        btnSaveKey = findViewById(R.id.btnSaveKey)

        startOrbIdleAnimation()
        tts = TextToSpeech(this, this)

        val savedKey = getSavedApiKey()
        if (savedKey.isNotBlank()) {
            etApiKey?.setText(savedKey)
        }

        // Abre ou esconde o painel de configurações ao tocar na engrenagem
        btnSettings.setOnClickListener {
            panelSettings.visibility = if (panelSettings.visibility == View.VISIBLE) {
                View.GONE
            } else {
                View.VISIBLE
            }
        }

        // Tocar direto na orbe também pausa ou retoma a escuta
        viewOrb.setOnClickListener {
            toggleListeningState()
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
    }

    private fun startOrbIdleAnimation() {
        val scaleX = PropertyValuesHolder.ofFloat(View.SCALE_X, 0.94f, 1.06f)
        val scaleY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.94f, 1.06f)
        val alpha = PropertyValuesHolder.ofFloat(View.ALPHA, 0.78f, 1.0f)

        idleAnimator = ObjectAnimator.ofPropertyValuesHolder(viewOrb, scaleX, scaleY, alpha).apply {
            duration = 1600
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
            idleAnimator?.pause()
            viewOrb.alpha = 0.35f
            tvStatus.text = "Escuta pausada (toque na esfera para ativar)"
        } else {
            isListeningEnabled = true
            btnToggleListen.text = "Pausar escuta"
            viewOrb.alpha = 1.0f
            idleAnimator?.resume()
            tvStatus.text = "Ouvindo..."
            scheduleNextListen(250L)
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(ptBrLocale)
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
                        scheduleNextListen(500L)
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    isSpeaking = false
                    if (isListeningEnabled && !isBusyRequest) {
                        scheduleNextListen(600L)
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
            scheduleNextListen(400L)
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
                scheduleNextListen(400L)
            } else {
                isListeningEnabled = false
                btnToggleListen.text = "Retomar escuta"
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
                }

                override fun onBeginningOfSpeech() {}

                override fun onRmsChanged(rmsdB: Float) {
                    if (isListeningEnabled && !isSpeaking && !isBusyRequest) {
                        val boost = 1.0f + (rmsdB.coerceIn(0f, 10f) * 0.025f)
                        viewOrb.scaleX = boost
                        viewOrb.scaleY = boost
                    }
                }

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    isRecognizing = false
                    viewOrb.scaleX = 1.0f
                    viewOrb.scaleY = 1.0f
                }

                override fun onError(error: Int) {
                    isRecognizing = false
                    if (isListeningEnabled && !isSpeaking && !isBusyRequest) {
                        val delay = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 400L
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1200L
                            else -> 900L
                        }
                        scheduleNextListen(delay)
                    }
                }

                override fun onResults(results: Bundle?) {
                    isRecognizing = false
                    val spokenText = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                        .trim()

                    if (spokenText.isNotBlank()) {
                        handleSpokenInput(spokenText)
                    } else if (isListeningEnabled && !isSpeaking && !isBusyRequest) {
                        scheduleNextListen(400L)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {}

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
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
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }

            try {
                isRecognizing = true
                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                isRecognizing = false
                scheduleNextListen(1000L)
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
        val lower = spokenText.lowercase(ptBrLocale)
        val hasMaxWake = lower.contains("max")

        if (!hasMaxWake) {
            if (isListeningEnabled && !isSpeaking && !isBusyRequest) {
                scheduleNextListen(300L)
            }
            return
        }

        val greetingPrefix = when {
            lower.contains("bom dia") -> "Bom dia! "
            lower.contains("boa tarde") -> "Boa tarde! "
            lower.contains("boa noite") -> "Boa noite! "
            else -> ""
        }

        val commandOnly = spokenText
            .replace(Regex("(?i)\\b(bom dia|boa tarde|boa noite),?\\s*max\\b"), "")
            .replace(Regex("(?i)\\bmax\\b"), "")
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
        tvStatus.text = "Pensando..."
        queryGemini(apiKey, commandOnly, greetingPrefix)
    }

    private fun handleLocalCommand(command: String, greetingPrefix: String): Boolean {
        val cmdLower = command.lowercase(ptBrLocale)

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
                    connectTimeout = 15000
                    readTimeout = 25000
                }

                val bodyJson = JSONObject().apply {
                    put("contents", JSONArray().apply {
                        put(JSONObject().apply {
                            put("parts", JSONArray().apply {
                                put(JSONObject().apply {
                                    put(
                                        "text",
                                        "Você é o Max, um assistente de voz em português do Brasil. Responda de forma clara, direta e natural, sem formatação excessiva: $prompt"
                                    )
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
                        speakAndShow("${greetingPrefix}Não consegui falar com o Gemini (código $code).")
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
                    .trim()

                val finalText = if (answer.isNotBlank()) "$greetingPrefix$answer" else "${greetingPrefix}Sem resposta do modelo."

                runOnUiThread {
                    isBusyRequest = false
                    speakAndShow(finalText)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    isBusyRequest = false
                    speakAndShow("${greetingPrefix}Erro de rede: ${e.localizedMessage ?: "falha na conexão"}")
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
            scheduleNextListen(500L)
        }
    }

    override fun onPause() {
        super.onPause()
        stopContinuousListening()
    }

    override fun onResume() {
        super.onResume()
        if (isListeningEnabled && !isSpeaking && !isBusyRequest) {
            scheduleNextListen(350L)
        }
    }

    override fun onDestroy() {
        idleAnimator?.cancel()
        stopContinuousListening()
        speechRecognizer?.destroy()
        speechRecognizer = null
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
