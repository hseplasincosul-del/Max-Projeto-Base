package com.max.app

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_main)
            val tvStatus = findViewById<TextView?>(R.id.tvStatus)
            tvStatus?.text = "Max iniciado com sucesso"
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
