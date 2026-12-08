package com.max.app

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnToggleService: Button
    private lateinit var btnAccessibilitySettings: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        btnToggleService = findViewById(R.id.btnToggleService)
        btnAccessibilitySettings = findViewById(R.id.btnAccessibilitySettings)

        updateStatusText()

        btnToggleService.setOnClickListener {
            val serviceIntent = Intent(this, MaxBackgroundService::class.java)
            try {
                ContextCompat.startForegroundService(this, serviceIntent)
                tvStatus.text = getString(R.string.status_service_started)
            } catch (e: Exception) {
                tvStatus.text = getString(R.string.status_error, e.localizedMessage ?: "erro")
            }
        }

        btnAccessibilitySettings.setOnClickListener {
            try {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                startActivity(intent)
            } catch (e: Exception) {
                tvStatus.text = getString(R.string.status_error, e.localizedMessage ?: "erro")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateStatusText()
    }

    private fun updateStatusText() {
        val accessibilityEnabled = MaxAccessibilityService.isRunning
        val serviceRunning = MaxBackgroundService.isRunning
        tvStatus.text = getString(
            R.string.status_summary,
            if (serviceRunning) "Ativo" else "Parado",
            if (accessibilityEnabled) "Ativo" else "Inativo"
        )
    }
}
