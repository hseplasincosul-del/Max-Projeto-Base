package com.max.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.EditText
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
    private lateinit var btnListen: Button
    private var etApiKey: EditText? = null
    private var btnSaveKey: Button? = null

    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    private val requestRecordAudioCode = 101
    private val requestSpeechCode = 102

    private val prefsName = "max_prefs"
    private val keyGeminiApi = "gemini_api_key"
    private val geminiModel = "gemini-3.5-flash-lite"
    private val ptBrLocale = Locale("pt", "BR")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        btnListen = findViewById(R.id.btnListen)
        etApiKey = findViewById(R.id.etApiKey)
        btnSaveKey = findViewById(R.id.btnSaveKey)

        tts = TextToSpeech(this, this)
        checkAudioPermission()

        val savedKey = getSavedApiKey()
        if (savedKey.isNotBlank()) {
            etApiKey?.setText(savedKey)
        }

        btnSaveKey?.setOnClickListener {
            val typedKey = etApiKey?.text?.toString()?.trim().orEmpty()
            saveApiKey(typedKey)
            if (typedKey.isNotBlank()) {
                speakAndShow("Chave da API salva com sucesso.")
            } else {
                speakAndShow("Chave da API removida.")
            }
        }

        btnListen.setOnClickListener {
            startListening("Fale com o Max (ex: Bom dia, Max)...")
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(ptBrLocale)
            isTtsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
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

    private fun checkAudioPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                requestRecordAudioCode
            )
        }
    }

    private fun startListening(promptText: String) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            speakAndShow("Reconhecimento de voz indisponível neste aparelho.")
            return
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_PROMPT, promptText)
        }

        @Suppress("DEPRECATION")
        startActivityForResult(intent, requestSpeechCode)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == requestSpeechCode && resultCode == RESULT_OK) {
            val spokenText = data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                .orEmpty()
                .trim()

            if (spokenText.isBlank()) return
            handleSpokenInput(spokenText)
        }
    }

    private fun handleSpokenInput(spokenText: String) {
        val lower = spokenText.lowercase(ptBrLocale)
        val hasMaxWake = lower.contains("max")

        if (!hasMaxWake) {
            speakAndShow("Você disse: \"$spokenText\". Diga 'Bom dia, Max' para ativar meus comandos.")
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
                "${greetingPrefix}Como posso ajudar você hoje?"
            } else {
                "Estou ouvindo, pode falar seu comando."
            }
            speakAndShow(reply)
            return
        }

        if (handleLocalCommand(commandOnly, greetingPrefix)) {
            return
        }

        val apiKey = getSavedApiKey()
        if (apiKey.isBlank()) {
            speakAndShow("${greetingPrefix}Você disse \"$commandOnly\", mas ainda não salvou a chave da API do Gemini.")
            return
        }

        tvStatus.text = "${greetingPrefix}Consultando o Gemini sobre: \"$commandOnly\"..."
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
                        speakAndShow("${greetingPrefix}Não consegui falar com o Gemini agora (código $code).")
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

                val finalText = if (answer.isNotBlank()) "$greetingPrefix$answer" else "${greetingPrefix}Não recebi resposta do modelo."

                runOnUiThread {
                    speakAndShow(finalText)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    speakAndShow("${greetingPrefix}Erro de conexão ao consultar o Gemini: ${e.localizedMessage ?: "falha na rede"}")
                }
            }
        }.start()
    }

    private fun speakAndShow(text: String) {
        tvStatus.text = text
        if (isTtsReady) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "max_utterance")
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
