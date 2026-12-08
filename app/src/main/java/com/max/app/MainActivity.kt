package com.max.app

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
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
    private var isRecognizing = false
    private var isBusyRequest = false
    private var handledCurrentUtterance = false
    private var pendingAfterPermissionsAction: (() -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val requestPermissionsCode = 101

    private val prefsName = "max_prefs"
    private val keyGeminiApi = "gemini_api_key"
    private val keyPreferencesNotes = "user_preferences_notes"
    private val geminiModel = "gemini-2.5-flash-lite"
    private val ptBrLocale = Locale("pt", "BR")

    private val maxSystemInstruction = """
        Você é o Max, um assistente pessoal em português do Brasil.
        Fale como uma pessoa real conversando no dia a dia: tom leve, humano, natural, fluido e direto, sem soar robótico ou formal demais.
        Regras:
        1. Não use markdown, asteriscos, listas ou emojis.
        2. Seja breve (1 a 2 frases curtas), ideal para ouvir em voz alta.
        3. Nunca invente informações em tempo real; se não souber ou não tiver dado ao vivo, diga de forma simples e natural.
    """.trimIndent()

    private val cameraCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val photoBitmap = result.data?.extras?.get("data") as? Bitmap
            if (photoBitmap != null) {
                speakAndShow("Foto tirada com sucesso.")
            } else {
                speakAndShow("Foto capturada.")
            }
        } else {
            speakAndShow("A captura da foto foi cancelada.")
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
                speakAndShow("Pronto, salvei sua chave.")
            } else {
                speakAndShow("Chave removida.")
            }
        }

        requestCorePermissionsAndStart {
            initSpeechRecognizer()
            scheduleNextListen(250L)
        }

        if (isListeningEnabled) {
            MaxBackgroundService.start(this)
        }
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
                btnToggleListen.text = "Retomar escuta"
                MaxBackgroundService.stop(this)
                tvStatus.text = "Permissão de microfone negada."
                pendingAfterPermissionsAction = null
                return
            }

            if (speechRecognizer == null) {
                initSpeechRecognizer()
            }

            val action = pendingAfterPermissionsAction
            pendingAfterPermissionsAction = null
            if (action != null) {
                action.invoke()
            } else if (isListeningEnabled && !isSpeaking && !isBusyRequest) {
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
        if (isListeningEnabled && !isBusyRequest) {
            tvStatus.text = "Te ouvindo..."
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
            tvStatus.text = "Te ouvindo..."
            scheduleNextListen(180L)
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(ptBrLocale)
            tts?.setSpeechRate(1.03f)
            tts?.setPitch(0.98f)
            isTtsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isSpeaking = true
                    stopContinuousListening()
                }

                override fun onDone(utteranceId: String?) {
                    isSpeaking = false
                    if (isListeningEnabled && !isBusyRequest) {
                        runOnUiThread { tvStatus.text = "Te ouvindo..." }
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
            if (!hasPermission(Manifest.permission.RECORD_AUDIO)) return@postDelayed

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
                "${greetingPrefix}Como posso te ajudar?"
            } else {
                "Pode falar."
            }
            speakAndShow(reply)
            return
        }

        if (handleLocalCommand(commandOnly, greetingPrefix)) {
            return
        }

        val apiKey = getSavedApiKey()
        if (apiKey.isBlank()) {
            speakAndShow("${greetingPrefix}Coloque sua chave da API na engrenagem ali em cima pra eu conversar.")
            return
        }

        isBusyRequest = true
        stopContinuousListening()
        tvStatus.text = "Só um segundo..."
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

        if (cmdLower.contains("clima") || cmdLower.contains("tempo agora") || cmdLower.contains("previsao do tempo") || cmdLower.contains("temperatura")) {
            fetchCurrentWeather(greetingPrefix)
            return true
        }

        if (cmdLower.contains("onde estou") || cmdLower.contains("minha localizacao") || cmdLower.contains("meu local")) {
            fetchCurrentLocationName(greetingPrefix)
            return true
        }

        if (cmdLower.contains("tira uma foto") || cmdLower.contains("tirar uma foto") || cmdLower.contains("abre a camera") || cmdLower.contains("abrir a camera")) {
            ensurePermission(
                Manifest.permission.CAMERA,
                onGranted = {
                    val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                    if (intent.resolveActivity(packageManager) != null) {
                        speakAndShow("${greetingPrefix}Abrindo a câmera.")
                        cameraCaptureLauncher.launch(intent)
                    } else {
                        speakAndShow("${greetingPrefix}Não encontrei um aplicativo de câmera disponível.")
                    }
                },
                onDeniedMessage = "${greetingPrefix}Preciso da permissão da câmera para tirar foto."
            )
            return true
        }

        if (cmdLower.startsWith("lembre que ") || cmdLower.startsWith("anote que ")) {
            val note = command.substringAfter("que ", "").trim()
            if (note.isNotBlank()) {
                savePreferencesNote(note)
                speakAndShow("${greetingPrefix}Beleza, anotei: $note.")
                return true
            }
        }

        if (cmdLower.contains("o que voce anotou") || cmdLower.contains("minha anotacao")) {
            val saved = getSavedPreferencesNote()
            val msg = if (saved.isNotBlank()) "Você anotou: $saved." else "Você ainda não tem nenhuma anotação salva."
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
                isBusyRequest = true
                stopContinuousListening()
                tvStatus.text = "Buscando localização..."
                Thread {
                    val loc = getBestDeviceLocation()
                    val msg = if (loc != null) {
                        val city = resolveCityLabel(loc.latitude, loc.longitude)
                        "${greetingPrefix}Você está em $city."
                    } else {
                        "${greetingPrefix}Não consegui pegar sua localização agora. Veja se o GPS está ligado."
                    }
                    runOnUiThread {
                        isBusyRequest = false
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
                isBusyRequest = true
                stopContinuousListening()
                tvStatus.text = "Vendo o clima..."
                Thread {
                    try {
                        val loc = getBestDeviceLocation()
                        if (loc == null) {
                            runOnUiThread {
                                isBusyRequest = false
                                speakAndShow("${greetingPrefix}Não consegui ler o GPS agora. Veja se a localização está ativada.")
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
                                isBusyRequest = false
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
                            isBusyRequest = false
                            speakAndShow(msg)
                        }
                    } catch (_: Exception) {
                        runOnUiThread {
                            isBusyRequest = false
                            speakAndShow("${greetingPrefix}Tive um problema para buscar o clima agora.")
                        }
                    }
                }.start()
            },
            onDeniedMessage = "${greetingPrefix}Preciso da permissão de localização para ver o clima da sua cidade."
        )
    }

    private fun describeWeatherCode(code: Int): String {
        return when (code) {
            0 -> "o tempo está limpo"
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
                    "$maxSystemInstruction\nLembrete salvo do usuário: $savedNote"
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
                    isBusyRequest = false
                    speakAndShow(finalText)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    isBusyRequest = false
                    speakAndShow("${greetingPrefix}Sem conexão no momento, tenta de novo já já.")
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
