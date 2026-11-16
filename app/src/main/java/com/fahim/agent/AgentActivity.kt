package com.fahim.agent

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.fahim.agent.agent.AgentHub
import com.fahim.agent.agent.GeminiClient
import com.fahim.agent.agent.ProjectionService

/**
 * Agent console: task lanes (one per colored cursor), voice capture,
 * live log, AI brain settings, screen-vision consent and the big STOP.
 */
class AgentActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView
    private lateinit var ivPreview: ImageView
    private lateinit var lanes: List<View>
    private lateinit var taskFields: List<EditText>
    private lateinit var chips: List<Button>
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnMic: Button
    private lateinit var btnCapture: Button
    private lateinit var btnNotif: Button
    private lateinit var etKey: EditText
    private lateinit var etModel: EditText
    private lateinit var etSteps: EditText
    private lateinit var cbVision: CheckBox
    private lateinit var cbSpeak: CheckBox

    private var agentCount = 1
    private var pendingStart = false
    private var speech: SpeechRecognizer? = null

    private val prefs by lazy { getSharedPreferences("agent_prefs", MODE_PRIVATE) }

    private val frameReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val bmp = ProjectionService.latestPreview
            if (bmp != null) ivPreview.setImageBitmap(bmp)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_agent)

        tvStatus = findViewById(R.id.tvStatus)
        tvLog = findViewById(R.id.tvLog)
        ivPreview = findViewById(R.id.ivPreview)
        lanes = listOf(findViewById(R.id.lane1), findViewById(R.id.lane2), findViewById(R.id.lane3))
        taskFields = listOf(
            findViewById(R.id.etTask1), findViewById(R.id.etTask2), findViewById(R.id.etTask3)
        )
        chips = listOf(findViewById(R.id.btnA1), findViewById(R.id.btnA2), findViewById(R.id.btnA3))
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnMic = findViewById(R.id.btnMic)
        btnCapture = findViewById(R.id.btnCapture)
        btnNotif = findViewById(R.id.btnNotif)
        etKey = findViewById(R.id.etKey)
        etModel = findViewById(R.id.etModel)
        etSteps = findViewById(R.id.etSteps)
        cbVision = findViewById(R.id.cbVision)
        cbSpeak = findViewById(R.id.cbSpeak)

        agentCount = prefs.getInt("agent_count", 1)
        etKey.setText(prefs.getString("api_key", ""))
        etModel.setText(prefs.getString("model", GeminiClient.DEFAULT_MODEL))
        etSteps.setText(prefs.getString("max_steps", "30"))
        cbVision.isChecked = prefs.getBoolean("vision", true)
        cbSpeak.isChecked = prefs.getBoolean("speak", true)

        chips[0].setOnClickListener { setCount(1) }
        chips[1].setOnClickListener { setCount(2) }
        chips[2].setOnClickListener { setCount(3) }

        btnStart.setOnClickListener { onStartPressed() }
        btnStop.setOnClickListener {
            AgentHub.stopAll()
            refresh()
        }
        btnMic.setOnClickListener { onMicPressed() }
        btnCapture.setOnClickListener { onCapturePressed() }
        btnNotif.setOnClickListener {
            try {
                startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } catch (_: Throwable) {
            }
        }

        setCount(agentCount)
        refresh()
        handleStopIntent()
    }

    private fun handleStopIntent() {
        if (intent?.getBooleanExtra("stop", false) == true) {
            AgentHub.stopAll()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleStopIntent()
        refresh()
    }

    private fun setCount(n: Int) {
        agentCount = n
        prefs.edit().putInt("agent_count", n).apply()
        for (i in 0 until 3) {
            lanes[i].visibility = if (i < n) View.VISIBLE else View.GONE
            chips[i].alpha = if (i < n) 1f else 0.4f
        }
    }

    // ---------- start ----------

    private fun onStartPressed() {
        savePrefs()
        val tasks = (0 until agentCount).mapNotNull { i ->
            val t = taskFields[i].text.toString().trim()
            if (t.isEmpty()) null else t
        }
        if (tasks.isEmpty()) {
            toast("Give at least one task first")
            return
        }
        val key = etKey.text.toString().trim()
        if (key.isEmpty()) {
            toast("Paste your Gemini API key in AI BRAIN first")
            return
        }
        if (cbVision.isChecked && !ProjectionService.active) {
            pendingStart = true
            onCapturePressed()
            return
        }
        beginRun(tasks)
    }

    private fun beginRun(tasks: List<String>) {
        AgentHub.start(
            tasks,
            etKey.text.toString().trim(),
            etModel.text.toString().trim().ifEmpty { GeminiClient.DEFAULT_MODEL },
            etSteps.text.toString().toIntOrNull() ?: 30,
            cbVision.isChecked,
            cbSpeak.isChecked
        )
        refresh()
    }

    private fun savePrefs() {
        prefs.edit()
            .putString("api_key", etKey.text.toString().trim())
            .putString("model", etModel.text.toString().trim())
            .putString("max_steps", etSteps.text.toString().trim())
            .putBoolean("vision", cbVision.isChecked)
            .putBoolean("speak", cbSpeak.isChecked)
            .apply()
    }

    // ---------- screen vision ----------

    private fun onCapturePressed() {
        if (ProjectionService.active) {
            ProjectionService.requestStop(this)
            toast("Screen vision stopped")
            return
        }
        try {
            val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(mgr.createScreenCaptureIntent(), 42)
        } catch (t: Throwable) {
            toast("screen capture not available: ${t.message}")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42) {
            if (resultCode == RESULT_OK && data != null) {
                val svc = Intent(this, ProjectionService::class.java)
                    .putExtra("code", resultCode)
                    .putExtra("data", data)
                startForegroundService(svc)
                if (pendingStart) {
                    pendingStart = false
                    onStartPressed()
                }
            } else {
                pendingStart = false
                toast("Screen vision declined — agents will read text only")
            }
        }
    }

    // ---------- voice ----------

    private fun onMicPressed() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 43)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("No speech recognition on this phone")
            return
        }
        speech?.destroy()
        speech = SpeechRecognizer.createSpeechRecognizer(this)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, java.util.Locale.getDefault())
        }
        speech?.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val best = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!best.isNullOrBlank()) {
                    taskFields[0].setText(best)
                    toast("Heard: $best")
                    onStartPressed()
                } else {
                    toast("Did not catch that")
                }
            }

            override fun onError(error: Int) {
                toast("Voice error $error — try again")
            }

            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        speech?.startListening(intent)
        toast("Listening… speak your task")
    }

    // ---------- status + log ----------

    private fun refresh() {
        val sb = StringBuilder()
        sb.append("agents      ").append(if (AgentHub.running) "RUNNING (${AgentHub.agents.size})" else "idle").append('\n')
        sb.append("screen vision ").append(if (ProjectionService.active) "ON" else "off").append('\n')
        sb.append("api key     ").append(if (etKey.text.toString().trim().isNotEmpty()) "saved" else "missing").append('\n')
        sb.append("stop        ").append("console button or the running notification")
        tvStatus.text = sb.toString()
        btnStart.isEnabled = !AgentHub.running
        btnStart.alpha = if (AgentHub.running) 0.5f else 1f
        val bmp = ProjectionService.latestPreview
        if (bmp != null) ivPreview.setImageBitmap(bmp)
    }

    private fun renderLog(lines: List<AgentHub.LogLine>) {
        val sb = SpannableStringBuilder()
        for (line in lines) {
            val start = sb.length
            sb.append(line.text).append('\n')
            sb.setSpan(
                ForegroundColorSpan(line.color), start, sb.length - 1,
                SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        tvLog.text = sb
        findViewById<android.widget.ScrollView>(R.id.scrollAgent)
            .fullScroll(View.FOCUS_DOWN)
        refresh()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        AgentHub.setListener { lines -> renderLog(lines) }
        ContextCompat.registerReceiver(
            this, frameReceiver, IntentFilter(ProjectionService.ACTION_FRAME),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        refresh()
    }

    override fun onPause() {
        AgentHub.setListener(null)
        try {
            unregisterReceiver(frameReceiver)
        } catch (_: Throwable) {
        }
        super.onPause()
    }

    override fun onDestroy() {
        speech?.destroy()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 43 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            onMicPressed()
        }
    }
}
