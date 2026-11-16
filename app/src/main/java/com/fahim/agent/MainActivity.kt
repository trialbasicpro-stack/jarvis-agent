package com.fahim.agent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * Dashboard: the three grants (accessibility, notification access, mic)
 * plus the API key hint, then the console. Nothing else lives here.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        tvStatus = findViewById(R.id.tvStatus)

        findViewById<Button>(R.id.btnAccess).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Throwable) {
            }
        }
        findViewById<Button>(R.id.btnNotif).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } catch (_: Throwable) {
            }
        }
        findViewById<Button>(R.id.btnMic).setOnClickListener { askRuntime() }
        findViewById<Button>(R.id.btnConsole).setOnClickListener {
            startActivity(Intent(this, AgentActivity::class.java))
        }
    }

    private fun askRuntime() {
        val wanted = ArrayList<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            wanted.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (wanted.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, wanted.toTypedArray(), 41)
        }
    }

    private fun accessOn(): Boolean {
        val flat = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return flat.contains("com.fahim.agent/", ignoreCase = true)
    }

    private fun notifOn(): Boolean {
        val flat = Settings.Secure.getString(
            contentResolver, "enabled_notification_listeners"
        ) ?: return false
        return flat.contains("com.fahim.agent", ignoreCase = true)
    }

    private fun micOn(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun keyOn(): Boolean =
        getSharedPreferences("agent_prefs", MODE_PRIVATE)
            .getString("api_key", "").orEmpty().isNotBlank()

    private fun refresh() {
        val sb = StringBuilder()
        sb.append("control service     ").append(if (accessOn()) "ON" else "OFF").append('\n')
        sb.append("notification access ").append(if (notifOn()) "ON" else "OFF").append('\n')
        sb.append("microphone          ").append(if (micOn()) "OK" else "missing").append('\n')
        sb.append("gemini api key      ").append(if (keyOn()) "saved" else "not saved yet").append('\n')
        sb.append(if (accessOn()) "agents can act while the screen is awake" else "enable the service to let agents act")
        tvStatus.text = sb.toString()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }
}
