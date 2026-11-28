package com.bunny.assistant

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var keyField: EditText
    private lateinit var modelField: EditText
    private lateinit var status: TextView
    private lateinit var toggle: Button

    private fun prefs() = getSharedPreferences("bunny", Context.MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }

        root.addView(TextView(this).apply {
            text = "Bunny"
            textSize = 30f
            gravity = Gravity.CENTER_HORIZONTAL
        })
        root.addView(TextView(this).apply {
            text = "Start dabao, phir kabhi bhi bolo: \"Hey Bunny\""
            textSize = 15f
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, pad / 2, 0, pad)
        })

        keyField = EditText(this).apply {
            hint = "Gemini API key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs().getString("key", ""))
        }
        root.addView(keyField)

        modelField = EditText(this).apply {
            hint = "Model"
            setText(prefs().getString("model", "gemini-3.5-flash"))
        }
        root.addView(modelField)

        toggle = Button(this).apply {
            textSize = 20f
            setOnClickListener { onToggle() }
        }
        root.addView(toggle)

        status = TextView(this).apply {
            textSize = 15f
            setPadding(0, pad, 0, pad)
        }
        root.addView(status)

        root.addView(Button(this).apply {
            text = "1) Battery: No restrictions"
            setOnClickListener { openBatterySettings() }
        })
        root.addView(Button(this).apply {
            text = "2) Allow opening apps (Display over other apps)"
            setOnClickListener { openOverlaySettings() }
        })

        setContentView(ScrollView(this).apply { addView(root) })
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val running = VoiceService.running
        toggle.text = if (running) "Stop Bunny" else "Start Bunny"
        status.text = if (running) "Bunny sun raha hai. Bolo: Hey Bunny" else "Bunny band hai."
    }

    private fun onToggle() {
        if (VoiceService.running) {
            stopService(Intent(this, VoiceService::class.java))
            VoiceService.running = false
            refresh()
            return
        }
        val key = keyField.text.toString().trim()
        if (key.isEmpty()) {
            Toast.makeText(this, "Pehle Gemini API key paste karo", Toast.LENGTH_LONG).show()
            return
        }
        prefs().edit()
            .putString("key", key)
            .putString("model", modelField.text.toString().trim().ifEmpty { "gemini-3.5-flash" })
            .apply()

        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 1)
        } else {
            startVoice()
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startVoice()
        } else {
            Toast.makeText(this, "Mic permission zaroori hai", Toast.LENGTH_LONG).show()
        }
    }

    private fun startVoice() {
        startForegroundService(Intent(this, VoiceService::class.java))
        VoiceService.running = true
        refresh()
    }

    private fun openBatterySettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun openOverlaySettings() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }
}
