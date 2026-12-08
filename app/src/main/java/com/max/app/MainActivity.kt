package com.max.app

import android.Manifest
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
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
import android.text.InputType
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private enum class PendingFlow {
        NONE,
        MSG_TYPE,
        MSG_RECIPIENT,
        MSG_BODY,
        MSG_CONFIRM,
        EMAIL_RECIPIENT,
        EMAIL_SUBJECT,
        EMAIL_BODY
    }

    private lateinit var btnApiKey: ImageButton
    private lateinit var voiceStage: LinearLayout
    private lateinit var tvModeLabel: TextView
    private lateinit var tvSpokenSubtitle: TextView

    private var tts: TextToSpeech? = null
    private var ttsReady: Boolean = false
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningNow: Boolean = false

    private var pendingFlow: PendingFlow = PendingFlow.NONE
    private var draftMsgType: String = "whatsapp"
    private var draftMsgRecipientName: String = ""
    private var draftMsgPhone: String = ""
    private var draftMsgText: String = ""
    private var draftEmailTo: String = ""
    private var draftEmailSubject: String = ""
    private var draftEmailBody: String = ""

    private val conversationHistory = mutableListOf<Pair<String, String>>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val micGranted = result[Manifest.permission.RECORD_AUDIO] == true
        if (micGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val bgLoc = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION
            )
            if (bgLoc != PackageManager.PERMISSION_GRANTED) {
                backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
        updateUiMode()
        if (micGranted && shouldKeepListening) {
            scheduleNextListen(250L)
        }
    }

    private val backgroundLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        updateUiMode()
    }

    private val takePictureLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        if (bitmap != null) {
            speakReply("Foto tirada, Maxwell.")
        } else {
            speakReply("Nenhuma foto foi tirada.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        activeActivity = this
        btnApiKey = findViewById(R.id.btnApiKey)
        voiceStage = findViewById(R.id.voiceStage)
        tvModeLabel = findViewById(R.id.tvModeLabel)
        tvSpokenSubtitle = findViewById(R.id.tvSpokenSubtitle)

        shouldKeepListening = true
        tts = TextToSpeech(this, this)
        ensureBackgroundServiceStarted()
        requestAllPermissions()

        btnApiKey.setOnClickListener { showApiKeyDialog() }
        voiceStage.setOnClickListener {
            shouldKeepListening = true
            ensureBackgroundServiceStarted()
            if (!isAwake) {
                wakeUpMax()
            } else {
                startActivityListening()
            }
        }

        updateUiMode()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("pt", "BR")
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isSpeakingTts = true
                    stopActivityListening()
                    MaxBackgroundService.instance?.stopServiceListening()
                }

                override fun onDone(utteranceId: String?) {
                    isSpeakingTts = false
                    if (shouldKeepListening) {
                        scheduleNextListen(250L)
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    isSpeakingTts = false
                    if (shouldKeepListening) {
                        scheduleNextListen(500L)
                    }
                }
            })
            ttsReady = true
        }
    }

    override fun onResume() {
        super.onResume()
        activeActivity = this
        isActivityVisible = true
        MaxBackgroundService.instance?.stopServiceListening()
        updateUiMode()
        if (shouldKeepListening && hasAudioPermission()) {
            scheduleNextListen(250L)
        }
    }

    override fun onPause() {
        super.onPause()
        isActivityVisible = false
        mainHandler.removeCallbacksAndMessages(null)
        stopActivityListening()
        if (shouldKeepListening && hasAudioPermission()) {
            ensureBackgroundServiceStarted()
            MaxBackgroundService.instance?.scheduleServiceListen(300L)
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        stopActivityListening()
        if (activeActivity === this) {
            activeActivity = null
            isActivityVisible = false
        }
        tts?.stop()
        tts?.shutdown()
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun prefs() = getSharedPreferences("max_assistant_prefs", Context.MODE_PRIVATE)

    private fun getSavedApiKey(): String = prefs()
        .getString("google_api_key", "")
        .orEmpty()
        .replace("\n", "")
        .replace("\r", "")
        .trim()

    private fun saveApiKey(key: String) {
        val cleaned = key.replace("\n", "").replace("\r", "").trim()
        prefs().edit().putString("google_api_key", cleaned).apply()
    }

    private fun showApiKeyDialog() {
        val prevKeepListening = shouldKeepListening
        stopActivityListening()

        val input = EditText(this).apply {
            setText(getSavedApiKey())
            hint = "Cole sua chave API do Google (AIza...)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setPadding(36, 24, 36, 24)
        }

        AlertDialog.Builder(this)
            .setTitle("Chave API do Google")
            .setView(input)
            .setPositiveButton("Salvar") { _, _ ->
                saveApiKey(input.text.toString())
                tvSpokenSubtitle.text = "Chave API salva."
                if (prevKeepListening && hasAudioPermission()) {
                    scheduleNextListen(350L)
                }
            }
            .setNegativeButton("Cancelar") { _, _ ->
                if (prevKeepListening && hasAudioPermission()) {
                    scheduleNextListen(350L)
                }
            }
            .show()
    }

    private fun requiredForegroundPermissions(): Array<String> {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_CONTACTS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return perms.toTypedArray()
    }

    private fun requestAllPermissions() {
        val missing = requiredForegroundPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val bgLoc = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION
            )
            if (bgLoc != PackageManager.PERMISSION_GRANTED) {
                backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
    }

    private fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureBackgroundServiceStarted() {
        try {
            val intent = Intent(this, MaxBackgroundService::class.java).apply {
                action = MaxBackgroundService.ACTION_START_LISTENING
            }
            ContextCompat.startForegroundService(this, intent)
        } catch (_: Exception) {
        }
    }

    private fun greetingForCurrentTime(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val period = when {
            hour < 12 -> "Bom dia"
            hour < 18 -> "Boa tarde"
            else -> "Boa noite"
        }
        return "$period, Maxwell, no que posso te ajudar?"
    }

    private fun wakeUpMax() {
        isAwake = true
        shouldKeepListening = true
        pendingFlow = PendingFlow.NONE
        ensureBackgroundServiceStarted()
        MaxBackgroundService.instance?.updateNotification("Escuta ativa")
        updateUiMode()
        if (!hasAudioPermission()) {
            requestAllPermissions()
            return
        }
        speakReply(greetingForCurrentTime())
    }

    private fun sleepMax() {
        isAwake = false
        shouldKeepListening = false
        pendingFlow = PendingFlow.NONE
        autoSendWhatsAppPending = false
        mainHandler.removeCallbacksAndMessages(null)
        stopActivityListening()
        MaxBackgroundService.instance?.stopServiceListening()
        MaxBackgroundService.instance?.updateNotification("Desligado")
        updateUiMode()
        speakReply("Tá bom, desligando os serviços.")
    }

    fun scheduleNextListen(delayMs: Long) {
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({
            if (!isFinishing && !isDestroyed && shouldKeepListening && !isSpeakingTts && hasAudioPermission()) {
                if (isActivityVisible) {
                    startActivityListening()
                } else {
                    ensureBackgroundServiceStarted()
                    MaxBackgroundService.instance?.scheduleServiceListen(100L)
                }
            }
        }, delayMs)
    }

    private fun startActivityListening() {
        if (!hasAudioPermission()) {
            requestAllPermissions()
            return
        }
        if (!shouldKeepListening || isSpeakingTts || isListeningNow || !isActivityVisible) return

        MaxBackgroundService.instance?.stopServiceListening()

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            tvSpokenSubtitle.text = "Reconhecimento de voz indisponível neste aparelho."
            return
        }

        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null

        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListeningNow = true
                    updateUiMode()
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    isListeningNow = false
                }

                override fun onError(error: Int) {
                    isListeningNow = false
                    if (shouldKeepListening && !isSpeakingTts) {
                        scheduleNextListen(400L)
                    }
                }

                override fun onResults(results: Bundle?) {
                    isListeningNow = false
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (text.isNotEmpty()) {
                        onUserSpoke(text)
                    } else if (shouldKeepListening && !isSpeakingTts) {
                        scheduleNextListen(300L)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotEmpty()) {
                        if (isAwake || partial.lowercase(Locale("pt", "BR")).contains("acorda")) {
                            tvSpokenSubtitle.text = partial
                        }
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 2)
        }

        try {
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            isListeningNow = false
            if (shouldKeepListening) {
                scheduleNextListen(600L)
            }
        }
    }

    private fun stopActivityListening() {
        isListeningNow = false
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
    }

    private fun isSleepCommand(normalized: String): Boolean {
        return normalized.contains("hora de dormir") ||
            normalized == "dormir" ||
            normalized == "tchau" ||
            normalized.startsWith("tchau ") ||
            normalized.contains("até depois") ||
            normalized.contains("ate depois")
    }

    private fun isWakeCommand(normalized: String): Boolean {
        return normalized.contains("acorda max") ||
            normalized.contains("acorda, max") ||
            normalized.contains("acorda")
    }

    fun onUserSpoke(rawText: String) {
        val normalized = rawText.lowercase(Locale("pt", "BR")).trim()

        if (isAwake && isSleepCommand(normalized)) {
            if (isActivityVisible) {
                tvSpokenSubtitle.text = rawText
            }
            sleepMax()
            return
        }

        if (!isAwake) {
            if (isWakeCommand(normalized)) {
                if (isActivityVisible) {
                    tvSpokenSubtitle.text = rawText
                }
                wakeUpMax()
            } else if (shouldKeepListening) {
                scheduleNextListen(250L)
            }
            return
        }

        if (isActivityVisible) {
            tvSpokenSubtitle.text = rawText
        }

        if (pendingFlow != PendingFlow.NONE) {
            handlePendingFlow(rawText, normalized)
            return
        }

        when {
            normalized.contains("que horas") || normalized.contains("hora atual") || normalized == "horas" -> {
                val hora = SimpleDateFormat("HH:mm", Locale("pt", "BR")).format(Date())
                speakReply("Agora são $hora, Maxwell.")
            }

            normalized.contains("clima") || normalized.contains("tempo") || normalized.contains("temperatura") || normalized.contains("localização") || normalized.contains("localizacao") -> {
                fetchWeatherAndLocation()
            }

            normalized.contains("tirar foto") || normalized.contains("tira foto") || normalized.contains("abrir camera") || normalized.contains("abrir câmera") || normalized == "camera" || normalized == "câmera" -> {
                openCamera()
            }

            normalized.contains("ligação de vídeo") || normalized.contains("ligacao de video") || normalized.contains("chamada de vídeo") || normalized.contains("chamada de video") || normalized.contains("videochamada") -> {
                startVideoCall()
            }

            normalized.startsWith("ligar para ") || normalized.startsWith("fazer ligação para ") || normalized.startsWith("fazer ligacao para ") || normalized.contains("ligação") || normalized.contains("ligacao") -> {
                val target = normalized
                    .removePrefix("fazer ligação para ")
                    .removePrefix("fazer ligacao para ")
                    .removePrefix("ligar para ")
                    .removePrefix("ligar ")
                    .trim()
                startPhoneCall(target)
            }

            normalized.contains("enviar mensagem") || normalized.contains("mandar mensagem") || normalized.contains("mensagem no whatsapp") || normalized.contains("mensagem whatsapp") -> {
                draftMsgType = "whatsapp"
                draftMsgRecipientName = ""
                draftMsgPhone = ""
                draftMsgText = ""
                pendingFlow = PendingFlow.MSG_TYPE
                speakReply("Qual tipo de mensagem você quer enviar? WhatsApp ou SMS?")
            }

            normalized.contains("enviar e-mail") || normalized.contains("enviar email") || normalized.contains("mandar email") || normalized.contains("mandar e-mail") -> {
                draftEmailTo = ""
                draftEmailSubject = ""
                draftEmailBody = ""
                pendingFlow = PendingFlow.EMAIL_RECIPIENT
                speakReply("Para quem você quer enviar o e-mail?")
            }

            (normalized.contains("tocar ") || normalized.contains("toca ")) && normalized.contains("spotify") -> {
                playOnSpotify(normalized)
            }

            normalized.contains("excluir alarme") || normalized.contains("apagar alarme") || normalized.contains("remover alarme") -> {
                speakReply("O Android não permite que um aplicativo exclua alarmes do sistema automaticamente. Vou abrir o relógio para você.")
                openApp("relógio")
            }

            normalized.contains("colocar alarme") || normalized.contains("criar alarme") || normalized.contains("definir alarme") || normalized.startsWith("alarme ") -> {
                setAlarmFromSpeech(normalized)
            }

            normalized.contains("print") || normalized.contains("captura de tela") || normalized.contains("capturar tela") -> {
                speakReply("O Android bloqueia tirar print de tela por comando interno sem ação do sistema. Use os botões físicos do aparelho ou o menu rápido.")
            }

            normalized.contains("gravar tela") || normalized.contains("gravação de tela") || normalized.contains("gravacao de tela") -> {
                speakReply("O Android exige confirmação do sistema para iniciar a gravação de tela. Vou abrir as configurações rápidas.")
                try {
                    startActivity(Intent(Settings.ACTION_CAST_SETTINGS))
                } catch (_: Exception) {
                }
            }

            normalized.startsWith("abrir ") -> {
                openApp(normalized.removePrefix("abrir ").trim())
            }

            normalized.contains("meus contatos") || normalized.contains("listar contatos") -> {
                readContacts()
            }

            normalized.contains("meus aplicativos") || normalized.contains("meus apps") || normalized.contains("listar aplicativos") -> {
                readInstalledApps()
            }

            else -> {
                val math = evaluateSimpleMath(normalized)
                if (math != null) {
                    val valueStr = if (math % 1.0 == 0.0) {
                        math.toLong().toString()
                    } else {
                        String.format(Locale("pt", "BR"), "%.2f", math)
                    }
                    speakReply("O resultado é $valueStr.")
                    return
                }

                val apiKey = getSavedApiKey()
                if (apiKey.isNotEmpty()) {
                    askGemini(rawText, apiKey)
                } else {
                    speakReply("Configure sua chave API do Google no botão no canto superior direito para conversas completas.")
                }
            }
        }
    }

    private fun handlePendingFlow(rawText: String, normalized: String) {
        when (pendingFlow) {
            PendingFlow.MSG_TYPE -> {
                draftMsgType = if (normalized.contains("sms")) "sms" else "whatsapp"
                pendingFlow = PendingFlow.MSG_RECIPIENT
                speakReply("Para quem você quer enviar?")
            }

            PendingFlow.MSG_RECIPIENT -> {
                val cleanedRecipient = normalized
                    .removePrefix("para ")
                    .trim()
                draftMsgRecipientName = if (cleanedRecipient.isNotEmpty()) cleanedRecipient else rawText.trim()
                draftMsgPhone = lookupPhone(draftMsgRecipientName) ?: rawText.filter { it.isDigit() }
                pendingFlow = PendingFlow.MSG_BODY
                speakReply("O que você quer dizer para $draftMsgRecipientName?")
            }

            PendingFlow.MSG_BODY -> {
                draftMsgText = rawText.trim()
                pendingFlow = PendingFlow.MSG_CONFIRM
                speakReply("Mensagem pronta para $draftMsgRecipientName: \"$draftMsgText\". Diga enviar mensagem para confirmar.")
            }

            PendingFlow.MSG_CONFIRM -> {
                if (normalized.contains("enviar mensagem") || normalized.contains("confirmar") || normalized == "sim") {
                    pendingFlow = PendingFlow.NONE
                    sendMessageIntent()
                } else if (normalized.contains("cancelar") || normalized == "não" || normalized == "nao") {
                    pendingFlow = PendingFlow.NONE
                    autoSendWhatsAppPending = false
                    speakReply("Mensagem cancelada.")
                } else {
                    speakReply("Diga enviar mensagem para confirmar ou cancelar para desistir.")
                }
            }

            PendingFlow.EMAIL_RECIPIENT -> {
                draftEmailTo = lookupEmail(rawText) ?: rawText.trim()
                pendingFlow = PendingFlow.EMAIL_SUBJECT
                speakReply("Qual é o assunto do e-mail?")
            }

            PendingFlow.EMAIL_SUBJECT -> {
                draftEmailSubject = rawText.trim()
                pendingFlow = PendingFlow.EMAIL_BODY
                speakReply("Qual é o corpo do e-mail?")
            }

            PendingFlow.EMAIL_BODY -> {
                draftEmailBody = rawText.trim()
                pendingFlow = PendingFlow.NONE
                sendEmailIntent()
            }

            PendingFlow.NONE -> {}
        }
    }

    private fun startPhoneCall(target: String) {
        val digits = target.filter { it.isDigit() }
        val number = if (digits.isNotEmpty()) digits else lookupPhone(target)?.filter { it.isDigit() }.orEmpty()
        try {
            val intent = if (number.isNotEmpty()) {
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number"))
            } else {
                Intent(Intent.ACTION_DIAL)
            }
            startActivity(intent)
            if (number.isNotEmpty()) {
                speakReply("Abrindo ligação para $target.")
            } else {
                speakReply("Abrindo o discador telefônico.")
            }
        } catch (_: Exception) {
            speakReply("Não foi possível abrir o aplicativo de ligação.")
        }
    }

    private fun startVideoCall() {
        try {
            val waIntent = packageManager.getLaunchIntentForPackage("com.whatsapp")
            if (waIntent != null) {
                startActivity(waIntent)
                speakReply("Abrindo o WhatsApp para ligação de vídeo.")
            } else {
                openApp("telefone")
            }
        } catch (_: Exception) {
            speakReply("Não foi possível iniciar a chamada de vídeo.")
        }
    }

    private fun playOnSpotify(command: String) {
        val query = command
            .replace("tocar", "")
            .replace("toca", "")
            .replace("no spotify", "")
            .replace("spotify", "")
            .trim()

        try {
            if (query.isNotEmpty()) {
                val searchIntent = Intent(Intent.ACTION_MAIN).apply {
                    action = MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH
                    setPackage("com.spotify.music")
                    putExtra(SearchManager.QUERY, query)
                    putExtra(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE)
                }
                startActivity(searchIntent)
                speakReply("Buscando $query no Spotify.")
            } else {
                openApp("spotify")
            }
        } catch (_: Exception) {
            openApp("spotify")
        }
    }

    private fun setAlarmFromSpeech(command: String) {
        val match = Regex("(\\d{1,2})(?:\\s*(?:e|:|horas?|h)\\s*(\\d{1,2}))?").find(command)
        val hour = match?.groupValues?.getOrNull(1)?.toIntOrNull()
        val minute = match?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0

        if (hour == null || hour !in 0..23 || minute !in 0..59) {
            speakReply("Diga o horário do alarme, por exemplo: colocar alarme para 7 horas.")
            return
        }

        try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, "Alarme Max")
            }
            startActivity(intent)
            speakReply("Definindo alarme para ${String.format(Locale("pt", "BR"), "%02d:%02d", hour, minute)}.")
        } catch (_: Exception) {
            speakReply("Não foi possível configurar o alarme neste aparelho.")
        }
    }

    private fun askGemini(userMessage: String, apiKey: String) {
        if (isActivityVisible) {
            tvSpokenSubtitle.text = "Pensando..."
        }
        ioExecutor.execute {
            val models = listOf("gemini-2.5-flash", "gemini-2.0-flash")
            var lastErrorMessage = "Erro ao conectar com a API do Google."

            for (model in models) {
                try {
                    val endpoint = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                    val contents = JSONArray()

                    for ((role, text) in conversationHistory.takeLast(8)) {
                        contents.put(
                            JSONObject()
                                .put("role", role)
                                .put("parts", JSONArray().put(JSONObject().put("text", text)))
                        )
                    }
                    contents.put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", userMessage)))
                    )

                    val payload = JSONObject()
                        .put(
                            "systemInstruction",
                            JSONObject().put(
                                "parts",
                                JSONArray().put(
                                    JSONObject().put(
                                        "text",
                                        "Você é o Max, assistente virtual pessoal de Maxwell. Responda em português do Brasil de forma natural, direta e clara, sem formatação longa, ideal para ser falada em voz alta."
                                    )
                                )
                            )
                        )
                        .put("contents", contents)

                    val conn = (endpoint.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 15000
                        readTimeout = 25000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        setRequestProperty("x-goog-api-key", apiKey)
                    }

                    conn.outputStream.use { os ->
                        os.write(payload.toString().toByteArray(Charsets.UTF_8))
                    }

                    val responseCode = conn.responseCode
                    val rawBody = if (responseCode in 200..299) {
                        conn.inputStream.bufferedReader().use { it.readText() }
                    } else {
                        conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    }
                    conn.disconnect()

                    if (responseCode in 200..299) {
                        val replyText = extractGeminiText(rawBody) ?: "Não consegui gerar resposta agora."
                        conversationHistory.add("user" to userMessage)
                        conversationHistory.add("model" to replyText)
                        mainHandler.post { speakReply(replyText) }
                        return@execute
                    } else {
                        val googleMsg = parseGoogleErrorMessage(rawBody)
                        lastErrorMessage = "Erro $responseCode na API do Google: $googleMsg"
                        if (responseCode == 400 || responseCode == 401 || responseCode == 403 || responseCode == 429) {
                            break
                        }
                    }
                } catch (e: Exception) {
                    lastErrorMessage = "Falha de rede com a API do Google: ${e.localizedMessage ?: "sem conexão"}"
                }
            }

            mainHandler.post { speakReply(lastErrorMessage) }
        }
    }

    private fun parseGoogleErrorMessage(rawBody: String): String {
        if (rawBody.isBlank()) return "resposta vazia"
        return try {
            val err = JSONObject(rawBody).optJSONObject("error")
            val msg = err?.optString("message", "").orEmpty()
            msg.ifBlank { rawBody.take(140) }
        } catch (_: Exception) {
            rawBody.take(140)
        }
    }

    private fun extractGeminiText(jsonText: String): String? {
        val root = JSONObject(jsonText)
        val candidates = root.optJSONArray("candidates") ?: return null
        val first = candidates.optJSONObject(0) ?: return null
        val content = first.optJSONObject("content") ?: return null
        val parts = content.optJSONArray("parts") ?: return null
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i)
            val txt = part?.optString("text", "").orEmpty()
            if (txt.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append(" ")
                sb.append(txt.trim())
            }
        }
        return sb.toString().ifEmpty { null }
    }

    private fun resolveCityAndNeighborhood(lat: Double, lon: Double): Pair<String?, String?> {
        return try {
            @Suppress("DEPRECATION")
            val geocoder = Geocoder(this, Locale("pt", "BR"))
            @Suppress("DEPRECATION")
            val addresses = geocoder.getFromLocation(lat, lon, 1)
            val addr = addresses?.firstOrNull()
            val neighborhood = addr?.subLocality?.trim()?.takeIf { it.isNotEmpty() }
            val city = (addr?.locality ?: addr?.subAdminArea)?.trim()?.takeIf { it.isNotEmpty() }
            city to neighborhood
        } catch (_: Exception) {
            null to null
        }
    }

    private fun fetchWeatherAndLocation() {
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            requestAllPermissions()
            return
        }

        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        var bestLocation: Location? = null
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            try {
                val loc = lm.getLastKnownLocation(provider)
                if (loc != null && (bestLocation == null || loc.accuracy < bestLocation.accuracy)) {
                    bestLocation = loc
                }
            } catch (_: Exception) {
            }
        }

        val lat = bestLocation?.latitude ?: -26.3044
        val lon = bestLocation?.longitude ?: -48.8487

        ioExecutor.execute {
            val (city, neighborhood) = resolveCityAndNeighborhood(lat, lon)
            val locationPhrase = when {
                city != null && neighborhood != null -> "em $city, bairro $neighborhood"
                city != null -> "em $city"
                neighborhood != null -> "no bairro $neighborhood"
                else -> "na sua localização atual"
            }

            try {
                val url = URL("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code&timezone=auto")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val current = JSONObject(body).optJSONObject("current")
                val temp = current?.optDouble("temperature_2m", Double.NaN) ?: Double.NaN
                val code = current?.optInt("weather_code", -1) ?: -1
                val cond = when (code) {
                    0 -> "céu limpo"
                    1, 2, 3 -> "parcialmente nublado"
                    45, 48 -> "com neblina"
                    51, 53, 55, 61, 63, 65, 80, 81, 82 -> "chovendo"
                    95, 96, 99 -> "com tempestade"
                    else -> "tempo estável"
                }
                val msg = if (!temp.isNaN()) {
                    "Você está $locationPhrase. Agora está $cond, com ${String.format(Locale("pt", "BR"), "%.1f", temp)} graus."
                } else {
                    "Você está $locationPhrase, mas não consegui obter a temperatura agora."
                }
                mainHandler.post { speakReply(msg) }
            } catch (_: Exception) {
                mainHandler.post { speakReply("Você está $locationPhrase, mas não consegui consultar o clima agora.") }
            }
        }
    }

    private fun openCamera() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestAllPermissions()
            return
        }
        try {
            takePictureLauncher.launch(null)
            speakReply("Abrindo a câmera.")
        } catch (_: Exception) {
            try {
                startActivity(Intent(MediaStore.ACTION_IMAGE_CAPTURE))
            } catch (_: Exception) {
                speakReply("Não foi possível abrir a câmera.")
            }
        }
    }

    private fun sendMessageIntent() {
        try {
            if (draftMsgType == "sms") {
                autoSendWhatsAppPending = false
                val smsIntent = Intent(Intent.ACTION_SENDTO).apply {
                    data = Uri.parse("smsto:$draftMsgPhone")
                    putExtra("sms_body", draftMsgText)
                }
                startActivity(smsIntent)
                speakReply("Abrindo SMS com a mensagem.")
                return
            }

            autoSendWhatsAppPending = true
            val digits = draftMsgPhone.filter { it.isDigit() }
            val intent = if (digits.isNotEmpty()) {
                Intent(Intent.ACTION_VIEW).apply {
                    data = Uri.parse("https://wa.me/$digits?text=${Uri.encode(draftMsgText)}")
                    setPackage("com.whatsapp")
                }
            } else {
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, draftMsgText)
                    setPackage("com.whatsapp")
                }
            }

            try {
                startActivity(intent)
            } catch (_: Exception) {
                val fallback = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, draftMsgText)
                }
                startActivity(fallback)
            }

            mainHandler.postDelayed({
                if (autoSendWhatsAppPending && !MaxAccessibilityService.isRunning) {
                    autoSendWhatsAppPending = false
                }
            }, 4000L)

            speakReply("Enviando mensagem no WhatsApp.")
        } catch (_: Exception) {
            autoSendWhatsAppPending = false
            speakReply("Não foi possível abrir o aplicativo de mensagem.")
        }
    }

    private fun sendEmailIntent() {
        try {
            val intent = Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:")
                if (draftEmailTo.contains("@")) {
                    putExtra(Intent.EXTRA_EMAIL, arrayOf(draftEmailTo))
                }
                putExtra(Intent.EXTRA_SUBJECT, draftEmailSubject)
                putExtra(Intent.EXTRA_TEXT, draftEmailBody)
            }
            startActivity(intent)
            speakReply("Abrindo e-mail.")
        } catch (_: Exception) {
            speakReply("Não foi possível abrir o aplicativo de e-mail.")
        }
    }

    private fun openApp(name: String) {
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val match = packageManager.queryIntentActivities(mainIntent, 0).firstOrNull {
            val label = it.loadLabel(packageManager)?.toString()?.lowercase(Locale("pt", "BR")).orEmpty()
            label.contains(name) || name.contains(label)
        }
        if (match != null) {
            val launch = packageManager.getLaunchIntentForPackage(match.activityInfo.packageName)
            if (launch != null) {
                startActivity(launch)
                speakReply("Abrindo ${match.loadLabel(packageManager)}.")
                return
            }
        }
        speakReply("Não encontrei o aplicativo $name.")
    }

    private fun readInstalledApps() {
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val names = packageManager.queryIntentActivities(mainIntent, 0)
            .mapNotNull { it.loadLabel(packageManager)?.toString()?.trim() }
            .distinct()
            .sorted()
            .take(12)
        if (names.isEmpty()) {
            speakReply("Não encontrei aplicativos.")
        } else {
            speakReply("Alguns aplicativos: ${names.joinToString(", ")}.")
        }
    }

    private fun readContacts() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            requestAllPermissions()
            return
        }
        val list = mutableListOf<String>()
        contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME),
            null,
            null,
            "${ContactsContract.Contacts.DISPLAY_NAME} ASC"
        )?.use { c ->
            val idx = c.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME)
            while (c.moveToNext() && list.size < 12) {
                val n = if (idx >= 0) c.getString(idx) else null
                if (!n.isNullOrBlank()) list.add(n)
            }
        }
        if (list.isEmpty()) {
            speakReply("Nenhum contato encontrado.")
        } else {
            speakReply("Contatos: ${list.joinToString(", ")}.")
        }
    }

    private fun lookupPhone(name: String): String? {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$name%"),
            null
        )?.use { c ->
            val idx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            if (c.moveToFirst() && idx >= 0) return c.getString(idx)
        }
        return null
    }

    private fun lookupEmail(name: String): String? {
        if (name.contains("@")) return name.trim()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        contentResolver.query(
            ContactsContract.CommonDataKinds.Email.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS),
            "${ContactsContract.CommonDataKinds.Email.DISPLAY_NAME} LIKE ?",
            arrayOf("%$name%"),
            null
        )?.use { c ->
            val idx = c.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
            if (c.moveToFirst() && idx >= 0) return c.getString(idx)
        }
        return null
    }

    private fun evaluateSimpleMath(input: String): Double? {
        val cleaned = input
            .replace("mais", "+")
            .replace("menos", "-")
            .replace("vezes", "*")
            .replace("por", "*")
            .replace("dividido por", "/")
            .replace("dividido", "/")
            .replace(",", ".")
        val tokens = mutableListOf<String>()
        val sb = StringBuilder()
        for (ch in cleaned) {
            if (ch.isDigit() || ch == '.') {
                sb.append(ch)
            } else if (ch == '+' || ch == '-' || ch == '*' || ch == '/' || ch == 'x') {
                if (sb.isNotEmpty()) {
                    tokens.add(sb.toString())
                    sb.clear()
                }
                tokens.add(if (ch == 'x') "*" else ch.toString())
            }
        }
        if (sb.isNotEmpty()) tokens.add(sb.toString())
        if (tokens.size < 3) return null

        var acc = tokens[0].toDoubleOrNull() ?: return null
        var i = 1
        while (i + 1 < tokens.size) {
            val op = tokens[i]
            val rhs = tokens[i + 1].toDoubleOrNull() ?: return null
            acc = when (op) {
                "+" -> acc + rhs
                "-" -> acc - rhs
                "*" -> acc * rhs
                "/" -> if (rhs == 0.0) return null else acc / rhs
                else -> return null
            }
            i += 2
        }
        return acc
    }

    private fun speakReply(text: String) {
        if (isActivityVisible) {
            tvSpokenSubtitle.text = text
        }
        if (ttsReady) {
            isSpeakingTts = true
            stopActivityListening()
            MaxBackgroundService.instance?.stopServiceListening()
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "max_speech")
        } else if (shouldKeepListening) {
            scheduleNextListen(350L)
        }
    }

    private fun updateUiMode() {
        if (!::tvModeLabel.isInitialized || !::tvSpokenSubtitle.isInitialized) return
        if (isAwake) {
            tvModeLabel.text = getString(R.string.mode_awake)
        } else {
            tvModeLabel.text = getString(R.string.mode_sleeping)
            tvSpokenSubtitle.text = getString(R.string.hint_wake)
        }
    }

    companion object {
        @Volatile
        var isAwake: Boolean = false

        @Volatile
        var shouldKeepListening: Boolean = true

        @Volatile
        var isSpeakingTts: Boolean = false

        @Volatile
        var isActivityVisible: Boolean = false

        @Volatile
        var autoSendWhatsAppPending: Boolean = false

        @Volatile
        private var activeActivity: MainActivity? = null

        fun dispatchBackgroundSpeechResult(context: Context, text: String) {
            val act = activeActivity
            if (act != null && !act.isFinishing && !act.isDestroyed) {
                act.mainHandler.post { act.onUserSpoke(text) }
            } else {
                val intent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                try {
                    context.startActivity(intent)
                } catch (_: Exception) {
                }
            }
        }
    }
}
