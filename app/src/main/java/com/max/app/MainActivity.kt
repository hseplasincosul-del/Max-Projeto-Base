private fun isAccessibilityServiceEnabled(): Boolean {
        val expectedComponent = "$packageName/${MaxAccessibilityService::class.java.name}"
        val enabledServices = android.provider.Settings.Secure.getString(
            contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabledServices.split(':').any { it.equals(expectedComponent, ignoreCase = true) }
    }

    private fun openAccessibilitySettings() {
        try {
            val intent = Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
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
