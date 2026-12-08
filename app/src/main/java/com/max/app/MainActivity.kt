package com.max.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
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

    private lateinit var tvStatus: TextView
    private lateinit var tvLastCommand: TextView
    private lateinit var tvResponse: TextView
    private lateinit var btnWakeMax: Button
    private lateinit var btnSleepMax: Button
    private lateinit var btnListenNow: Button
    private lateinit var btnPermissions: Button
    private lateinit var btnAccessibility: Button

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

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val micOk = result[Manifest.permission.RECORD_AUDIO] == true
        if (micOk) {
            speakAndShow("Permissões atualizadas. Diga Acorda, Max para iniciar a escuta.")
        } else {
            speakAndShow("Sem permissão de microfone o reconhecimento de voz não funciona. Ative nas configurações.")
        }
        refreshStatusUi()
    }

    private val takePictureLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        if (bitmap != null) {
            speakAndShow("Foto tirada com sucesso.")
        } else {
            speakAndShow("Nenhuma foto foi capturada.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvLastCommand = findViewById(R.id.tvLastCommand)
        tvResponse = findViewById(R.id.tvResponse)
        btnWakeMax = findViewById(R.id.btnWakeMax)
        btnSleepMax = findViewById(R.id.btnSleepMax)
        btnListenNow = findViewById(R.id.btnListenNow)
        btnPermissions = findViewById(R.id.btnPermissions)
        btnAccessibility = findViewById(R.id.btnAccessibility)

        tts = TextToSpeech(this, this)
        ensureBackgroundServiceStarted()
        requestEssentialPermissions()

        btnWakeMax.setOnClickListener { wakeMax() }
        btnSleepMax.setOnClickListener { sleepMax() }
        btnListenNow.setOnClickListener { startVoiceCapture(forceOnce = true) }
        btnPermissions.setOnClickListener { requestEssentialPermissions() }
        btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        refreshStatusUi()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("pt", "BR")
            ttsReady = true
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatusUi()
        if (isAwake && hasAudioPermission()) {
            scheduleNextListen(250L)
        }
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacksAndMessages(null)
        stopVoiceCapture()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        stopVoiceCapture()
        speechRecognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun requiredPermissions(): Array<String> {
        val list = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_CONTACTS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list.toTypedArray()
    }

    private fun requestEssentialPermissions() {
        val missing = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureBackgroundServiceStarted() {
        val intent = Intent(this, MaxBackgroundService::class.java)
        try {
            ContextCompat.startForegroundService(this, intent)
        } catch (_: Exception) {
            // Ignora falha caso o serviço já esteja ativo
        }
    }

    private fun wakeMax() {
        isAwake = true
        pendingFlow = PendingFlow.NONE
        ensureBackgroundServiceStarted()
        refreshStatusUi()
        speakAndShow("Estou acordado. Pode falar seu comando.")
        if (hasAudioPermission()) {
            scheduleNextListen(400L)
        } else {
            requestEssentialPermissions()
        }
    }

    private fun sleepMax() {
        isAwake = false
        pendingFlow = PendingFlow.NONE
        mainHandler.removeCallbacksAndMessages(null)
        stopVoiceCapture()
        ensureBackgroundServiceStarted()
        refreshStatusUi()
        speakAndShow("Hora de dormir. Escuta ativa desligada.")
    }

    private fun scheduleNextListen(delayMs: Long) {
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({
            if (!isFinishing && !isDestroyed && hasAudioPermission()) {
                startVoiceCapture(forceOnce = false)
            }
        }, delayMs)
    }

    private fun startVoiceCapture(forceOnce: Boolean) {
        if (!hasAudioPermission()) {
            requestEssentialPermissions()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            tvResponse.text = "Reconhecimento de voz indisponível neste aparelho."
            return
        }
        if (isListeningNow) return

        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        isListeningNow = true
                    }

                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        isListeningNow = false
                    }

                    override fun onError(error: Int) {
                        isListeningNow = false
                        if (isAwake && !forceOnce) {
                            scheduleNextListen(700L)
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        isListeningNow = false
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val spoken = matches?.firstOrNull()?.trim().orEmpty()
                        if (spoken.isNotEmpty()) {
                            handleSpokenInput(spoken)
                        }
                        if (isAwake && !forceOnce) {
                            scheduleNextListen(500L)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }

        try {
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            isListeningNow = false
        }
    }

    private fun stopVoiceCapture() {
        isListeningNow = false
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
        } catch (_: Exception) {
        }
    }

    private fun handleSpokenInput(rawText: String) {
        tvLastCommand.text = "Último comando: \"$rawText\""
        val normalized = rawText.lowercase(Locale("pt", "BR")).trim()

        if (normalized.contains("hora de dormir") || normalized == "dormir") {
            sleepMax()
            return
        }

        if (normalized.contains("acorda, max") || normalized.contains("acorda max")) {
            wakeMax()
            return
        }

        if (!isAwake && pendingFlow == PendingFlow.NONE) {
            tvResponse.text = "Max está dormindo. Diga \"Acorda, Max\" ou toque em Acorda, Max."
            return
        }

        if (pendingFlow != PendingFlow.NONE) {
            continueConversationFlow(rawText, normalized)
            return
        }

        when {
            normalized.contains("que horas") || normalized.contains("hora atual") || normalized == "horas" -> {
                val now = SimpleDateFormat("HH:mm", Locale("pt", "BR")).format(Date())
                speakAndShow("Agora são $now.")
            }

            normalized.contains("clima") || normalized.contains("tempo") || normalized.contains("temperatura") -> {
                fetchWeatherByLocation()
            }

            normalized.contains("tirar foto") || normalized.contains("tira foto") || normalized.contains("abrir camera") || normalized.contains("abrir câmera") -> {
                openCameraForPhoto()
            }

            normalized.contains("enviar mensagem") || normalized.contains("mandar mensagem") -> {
                draftMsgType = "whatsapp"
                draftMsgRecipientName = ""
                draftMsgPhone = ""
                draftMsgText = ""
                pendingFlow = PendingFlow.MSG_TYPE
                speakAndShow("Qual tipo de mensagem você quer enviar? WhatsApp ou SMS?")
            }

            normalized.contains("enviar e-mail") || normalized.contains("enviar email") || normalized.contains("mandar email") -> {
                draftEmailTo = ""
                draftEmailSubject = ""
                draftEmailBody = ""
                pendingFlow = PendingFlow.EMAIL_RECIPIENT
                speakAndShow("Para qual e-mail ou contato você quer enviar?")
            }

            normalized.startsWith("calcular") || normalized.startsWith("quanto e") || normalized.startsWith("quanto é") || containsMathExpression(normalized) -> {
                val exprText = normalized
                    .removePrefix("calcular")
                    .removePrefix("quanto é")
                    .removePrefix("quanto e")
                    .trim()
                val result = evaluateSimpleMath(exprText)
                if (result != null) {
                    val formatted = if (result % 1.0 == 0.0) result.toLong().toString() else String.format(Locale("pt", "BR"), "%.2f", result)
                    speakAndShow("O resultado de $exprText é $formatted.")
                } else {
                    speakAndShow("Não consegui calcular \"$exprText\".")
                }
            }

            normalized.contains("meus aplicativos") || normalized.contains("listar aplicativos") || normalized.contains("meus apps") -> {
                listInstalledApps()
            }

            normalized.contains("meus contatos") || normalized.contains("listar contatos") -> {
                listContacts()
            }

            normalized.startsWith("abrir ") -> {
                val targetApp = normalized.removePrefix("abrir ").trim()
                openAppByName(targetApp)
            }

            else -> {
                speakAndShow("Comando recebido: \"$rawText\". Você pode pedir as horas, clima, conta, foto, mensagem, e-mail, contatos ou aplicativos.")
            }
        }
    }

    private fun continueConversationFlow(rawText: String, normalized: String) {
        when (pendingFlow) {
            PendingFlow.MSG_TYPE -> {
                draftMsgType = if (normalized.contains("sms")) "sms" else "whatsapp"
                pendingFlow = PendingFlow.MSG_RECIPIENT
                speakAndShow("Para quem você quer enviar a mensagem?")
            }

            PendingFlow.MSG_RECIPIENT -> {
                draftMsgRecipientName = rawText.trim()
                draftMsgPhone = findContactPhone(draftMsgRecipientName) ?: extractDigits(rawText)
                pendingFlow = PendingFlow.MSG_BODY
                if (draftMsgPhone.isNotEmpty()) {
                    speakAndShow("Encontrei o número de $draftMsgRecipientName. O que você quer escrever na mensagem?")
                } else {
                    speakAndShow("Não achei número salvo para $draftMsgRecipientName. Qual o texto da mensagem?")
                }
            }

            PendingFlow.MSG_BODY -> {
                draftMsgText = rawText.trim()
                pendingFlow = PendingFlow.MSG_CONFIRM
                speakAndShow("Mensagem para $draftMsgRecipientName: \"$draftMsgText\". Diga \"enviar mensagem\" para confirmar.")
            }

            PendingFlow.MSG_CONFIRM -> {
                if (normalized.contains("enviar mensagem") || normalized.contains("confirmar") || normalized == "sim") {
                    pendingFlow = PendingFlow.NONE
                    dispatchMessageIntent()
                } else if (normalized.contains("cancelar") || normalized == "não" || normalized == "nao") {
                    pendingFlow = PendingFlow.NONE
                    speakAndShow("Envio de mensagem cancelado.")
                } else {
                    speakAndShow("Diga \"enviar mensagem\" para enviar ou \"cancelar\" para desistir.")
                }
            }

            PendingFlow.EMAIL_RECIPIENT -> {
                draftEmailTo = findContactEmail(rawText) ?: rawText.trim()
                pendingFlow = PendingFlow.EMAIL_SUBJECT
                speakAndShow("Qual é o assunto do e-mail?")
            }

            PendingFlow.EMAIL_SUBJECT -> {
                draftEmailSubject = rawText.trim()
                pendingFlow = PendingFlow.EMAIL_BODY
                speakAndShow("Qual é o corpo do e-mail?")
            }

            PendingFlow.EMAIL_BODY -> {
                draftEmailBody = rawText.trim()
                pendingFlow = PendingFlow.NONE
                dispatchEmailIntent()
            }

            PendingFlow.NONE -> {}
        }
    }

    private fun dispatchMessageIntent() {
        try {
            val intent = if (draftMsgType == "sms") {
                Intent(Intent.ACTION_SENDTO).apply {
                    data = Uri.parse("smsto:$draftMsgPhone")
                    putExtra("sms_body", draftMsgText)
                }
            } else {
                val cleanPhone = draftMsgPhone.filter { it.isDigit() }
                if (cleanPhone.isNotEmpty()) {
                    Intent(Intent.ACTION_VIEW).apply {
                        data = Uri.parse("https://wa.me/$cleanPhone?text=${Uri.encode(draftMsgText)}")
                    }
                } else {
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, draftMsgText)
                    }
                }
            }
            startActivity(intent)
            speakAndShow("Abrindo ${draftMsgType.uppercase(Locale.ROOT)} com a mensagem pronta.")
        } catch (e: Exception) {
            speakAndShow("Não foi possível abrir o app de mensagem: ${e.localizedMessage ?: "erro"}")
        }
    }

    private fun dispatchEmailIntent() {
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
            speakAndShow("Abrindo e-mail com assunto \"$draftEmailSubject\".")
        } catch (e: Exception) {
            speakAndShow("Não foi possível abrir o app de e-mail: ${e.localizedMessage ?: "erro"}")
        }
    }

    private fun openCameraForPhoto() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
            return
        }
        try {
            takePictureLauncher.launch(null)
            speakAndShow("Abrindo a câmera.")
        } catch (_: Exception) {
            try {
                startActivity(Intent(MediaStore.ACTION_IMAGE_CAPTURE))
            } catch (e: Exception) {
                speakAndShow("Erro ao abrir câmera: ${e.localizedMessage ?: "erro"}")
            }
        }
    }

    private fun fetchWeatherByLocation() {
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            return
        }

        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        var bestLocation: Location? = null
        for (provider in providers) {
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

        tvResponse.text = "Consultando clima para sua localização..."
        ioExecutor.execute {
            try {
                val url = URL("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code&timezone=auto")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val json = JSONObject(body)
                val current = json.optJSONObject("current")
                val temp = current?.optDouble("temperature_2m", Double.NaN) ?: Double.NaN
                val code = current?.optInt("weather_code", -1) ?: -1
                val desc = describeWeatherCode(code)
                val msg = if (!temp.isNaN()) {
                    "Na sua localização, está $desc com ${String.format(Locale("pt", "BR"), "%.1f", temp)} graus."
                } else {
                    "Não foi possível ler a temperatura agora."
                }
                mainHandler.post { speakAndShow(msg) }
            } catch (_: Exception) {
                mainHandler.post { speakAndShow("Sem conexão para consultar o clima no momento.") }
            }
        }
    }

    private fun describeWeatherCode(code: Int): String {
        return when (code) {
            0 -> "céu limpo"
            1, 2, 3 -> "parcialmente nublado"
            45, 48 -> "com neblina"
            51, 53, 55, 61, 63, 65, 80, 81, 82 -> "chovendo"
            95, 96, 99 -> "com tempestade"
            else -> "tempo estável"
        }
    }

    private fun listInstalledApps() {
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = packageManager.queryIntentActivities(mainIntent, 0)
            .mapNotNull { it.loadLabel(packageManager)?.toString()?.trim() }
            .distinct()
            .sorted()

        val preview = apps.take(15).joinToString(", ")
        speakAndShow("Encontrei ${apps.size} aplicativos. Exemplos: $preview.")
    }

    private fun openAppByName(spokenName: String) {
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val matches = packageManager.queryIntentActivities(mainIntent, 0)
        val found = matches.firstOrNull {
            val label = it.loadLabel(packageManager)?.toString()?.lowercase(Locale("pt", "BR")).orEmpty()
            label.contains(spokenName) || spokenName.contains(label)
        }
        if (found != null) {
            val launchIntent = packageManager.getLaunchIntentForPackage(found.activityInfo.packageName)
            if (launchIntent != null) {
                startActivity(launchIntent)
                speakAndShow("Abrindo ${found.loadLabel(packageManager)}.")
                return
            }
        }
        speakAndShow("Não encontrei nenhum aplicativo chamado \"$spokenName\".")
    }

    private fun listContacts() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS))
            return
        }
        val names = mutableListOf<String>()
        contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME),
            null,
            null,
            "${ContactsContract.Contacts.DISPLAY_NAME} ASC"
        )?.use { cursor ->
            val idx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME)
            while (cursor.moveToNext() && names.size < 15) {
                val n = if (idx >= 0) cursor.getString(idx) else null
                if (!n.isNullOrBlank()) names.add(n)
            }
        }
        if (names.isEmpty()) {
            speakAndShow("Nenhum contato encontrado na agenda.")
        } else {
            speakAndShow("Contatos: ${names.joinToString(", ")}.")
        }
    }

    private fun findContactPhone(queryName: String): String? {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$queryName%"),
            null
        )?.use { cursor ->
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            if (cursor.moveToFirst() && numIdx >= 0) {
                return cursor.getString(numIdx)
            }
        }
        return null
    }

    private fun findContactEmail(queryName: String): String? {
        if (queryName.contains("@")) return queryName.trim()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        contentResolver.query(
            ContactsContract.CommonDataKinds.Email.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS),
            "${ContactsContract.CommonDataKinds.Email.DISPLAY_NAME} LIKE ?",
            arrayOf("%$queryName%"),
            null
        )?.use { cursor ->
            val mailIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
            if (cursor.moveToFirst() && mailIdx >= 0) {
                return cursor.getString(mailIdx)
            }
        }
        return null
    }

    private fun extractDigits(text: String): String = text.filter { it.isDigit() }

    private fun containsMathExpression(text: String): Boolean {
        return text.contains("mais") || text.contains("menos") ||
            text.contains("vezes") || text.contains("dividido") ||
            text.contains("+") || text.contains("-") ||
            text.contains("*") || text.contains("/") || text.contains("x")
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
            .trim()

        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        for (ch in cleaned) {
            if (ch.isDigit() || ch == '.') {
                current.append(ch)
            } else if (ch == '+' || ch == '-' || ch == '*' || ch == '/' || ch == 'x') {
                if (current.isNotEmpty()) {
                    tokens.add(current.toString())
                    current.clear()
                }
                tokens.add(if (ch == 'x') "*" else ch.toString())
            }
        }
        if (current.isNotEmpty()) {
            tokens.add(current.toString())
        }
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

    private fun speakAndShow(message: String) {
        tvResponse.text = message
        if (ttsReady) {
            tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "max_utterance")
        }
    }

    private fun refreshStatusUi() {
        val listenState = if (isAwake) "Acordado" else "Dormindo"
        val svcState = if (MaxBackgroundService.isRunning) "Ativo" else "Parado"
        val accState = if (MaxAccessibilityService.isRunning) "Ativa" else "Inativa"
        tvStatus.text = getString(R.string.status_detail, listenState, svcState, accState)
    }

    companion object {
        @Volatile
        var isAwake: Boolean = false
    }
}
