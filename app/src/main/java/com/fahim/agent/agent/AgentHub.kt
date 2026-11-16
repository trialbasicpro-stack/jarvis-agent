package com.fahim.agent.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import com.fahim.agent.AgentActivity
import com.fahim.agent.R
import com.fahim.agent.service.AgentAccessibilityService

/**
 * The multi-agent core. Holds the accessibility service, runs N agents
 * round-robin on one scheduler thread (the phone has exactly one real
 * touch screen), draws each agent's cursor arrow in its own color, and
 * talks to the Gemini API once per agent step.
 */
object AgentHub {

    val COLORS = intArrayOf(0xFF00D2B8.toInt(), 0xFFFFB300.toInt(), 0xFFFF4DB8.toInt())

    const val ST_RUN = "working"
    const val ST_DONE = "done"
    const val ST_FAIL = "failed"
    const val ST_STOP = "stopped"

    data class AgentState(
        val id: Int,
        val color: Int,
        val task: String,
        @Volatile var status: String = ST_RUN,
        @Volatile var step: Int = 0,
        @Volatile var err: Int = 0,
        @Volatile var lastAction: String? = null,
        @Volatile var lastResult: String? = null,
        @Volatile var x: Float = -1f,
        @Volatile var y: Float = -1f,
        @Volatile var actionAt: Long = 0L,
        val history: MutableList<String> = ArrayList()
    )

    data class LogLine(val color: Int, val text: String)

    @Volatile private var svc: AgentAccessibilityService? = null
    @Volatile var running: Boolean = false
        private set

    @Volatile var agents: List<AgentState> = emptyList()
        private set

    @Volatile var apiKey: String = ""
    @Volatile var model: String = GeminiClient.DEFAULT_MODEL
    @Volatile var maxSteps: Int = 30
    @Volatile var vision: Boolean = true
    @Volatile var speak: Boolean = true

    private val logs = ArrayDeque<LogLine>()
    @Volatile private var listener: ((List<LogLine>) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    private var overlay: AgentOverlayView? = null
    private var wm: WindowManager? = null
    private var tts: TextToSpeech? = null

    // ---------- service binding ----------

    fun attach(s: AgentAccessibilityService) {
        svc = s
    }

    fun detach() {
        stopAll(quiet = true)
        svc = null
    }

    fun service(): AgentAccessibilityService? = svc

    fun appContext(): android.content.Context? = svc?.applicationContext

    // ---------- logging ----------

    fun setListener(l: ((List<LogLine>) -> Unit)?) {
        listener = l
        l?.invoke(snapshotLogs())
    }

    fun snapshotLogs(): List<LogLine> =
        synchronized(logs) { logs.toList() }

    fun log(agent: AgentState?, msg: String) {
        val color = agent?.color ?: 0xFF8FA1AD.toInt()
        val who = if (agent != null) "A${agent.id + 1}" else "hub"
        val line = LogLine(color, "[$who] $msg")
        synchronized(logs) {
            logs.addLast(line)
            while (logs.size > 250) logs.removeFirst()
        }
        main.post { listener?.invoke(snapshotLogs()) }
    }

    // ---------- run control ----------

    fun start(
        tasks: List<String>,
        key: String,
        model: String,
        steps: Int,
        visionOn: Boolean,
        speakOn: Boolean
    ): Boolean {
        if (running) {
            log(null, "agents already running — press STOP first")
            return false
        }
        val s = svc
        if (s == null) {
            log(null, "control service is OFF — enable it in settings first")
            return false
        }
        if (key.isBlank()) {
            log(null, "no Gemini API key — paste one in AI BRAIN first")
            return false
        }
        apiKey = key
        this.model = if (model.isBlank()) GeminiClient.DEFAULT_MODEL else model.trim()
        maxSteps = steps.coerceIn(5, 80)
        vision = visionOn
        speak = speakOn

        agents = tasks.take(3).mapIndexed { i, t ->
            AgentState(
                id = i,
                color = COLORS[i % COLORS.size],
                task = t.trim(),
                x = s.resources.displayMetrics.widthPixels / 2f,
                y = s.resources.displayMetrics.heightPixels / 2f
            )
        }
        if (agents.isEmpty()) {
            log(null, "no task given")
            return false
        }

        if (speak && tts == null) {
            tts = TextToSpeech(s.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    try {
                        tts?.language = java.util.Locale.getDefault()
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        wm = s.getSystemService(WindowManager::class.java)
        showOverlay()
        pushOverlay()
        notifyRunning()

        running = true
        val thread = Thread({ scheduler() }, "fahim-agent-scheduler")
        thread.start()
        agents.forEach { log(it, "task: ${it.task}") }
        return true
    }

    fun stopAll(quiet: Boolean = false) {
        agents.forEach { if (it.status == ST_RUN) it.status = ST_STOP }
        running = false
        main.post {
            removeOverlay()
            cancelRunningNotification()
        }
        if (!quiet) log(null, "all agents stopped")
    }

    private fun scheduler() {
        var i = 0
        while (running) {
            val alive = agents.filter { it.status == ST_RUN }
            if (alive.isEmpty()) break
            val a = alive[i % alive.size]
            i++
            try {
                stepOne(a)
            } catch (t: Throwable) {
                log(a, "step error: ${t.message ?: t.javaClass.simpleName}")
            }
            if (agents.none { it.status == ST_RUN }) break
            try {
                Thread.sleep(1300)
            } catch (_: InterruptedException) {
                break
            }
        }
        if (running) {
            running = false
        }
        main.post {
            removeOverlay()
            cancelRunningNotification()
            val done = agents.count { it.status == ST_DONE }
            val failed = agents.count { it.status == ST_FAIL }
            log(null, "run finished — $done done, $failed failed")
        }
    }

    private fun stepOne(a: AgentState) {
        a.step++
        if (a.step > maxSteps) {
            a.status = ST_FAIL
            log(a, "step limit ($maxSteps) reached — stopping this agent")
            return
        }
        val service = svc ?: return
        val dump = ScreenProbe.dump(service)
        if (dump == null) {
            a.lastResult = "screen not readable"
            log(a, "screen not readable yet")
            return
        }
        val shot = if (vision) ProjectionService.latestJpegB64 else null
        log(a, "step ${a.step}: thinking${if (shot != null) " + screen frame" else ""}")

        var reply: GeminiClient.Result? = null
        for (attempt in 1..2) {
            reply = GeminiClient.generate(apiKey, model, systemPrompt(), userPrompt(a, dump, shot), shot)
            if (reply.ok || !reply.retryable) break
            try {
                Thread.sleep(900)
            } catch (_: InterruptedException) {
                return
            }
        }
        if (reply == null || !reply.ok) {
            a.err++
            log(a, "AI error: ${reply?.error?.take(140) ?: "no reply"}")
            if (a.err >= 3) {
                a.status = ST_FAIL
                log(a, "AI unreachable 3 times — stopping this agent")
            } else {
                a.lastResult = "AI error — will retry"
            }
            return
        }
        a.err = 0

        val action = GeminiClient.parseAction(reply.text)
        if (action == null) {
            a.lastResult = "bad reply format"
            log(a, "reply was not JSON: ${reply.text.take(80)}")
            return
        }
        val name = action.optString("action")
        val result = Actions.execute(action, this, a)
        a.lastAction = name
        a.lastResult = result
        a.history.add("$name -> $result")
        while (a.history.size > 6) a.history.removeAt(0)

        when (name) {
            "done" -> {
                a.status = ST_DONE
                log(a, "DONE — $result")
                speak("Agent ${a.id + 1} finished")
            }
            "fail" -> {
                a.status = ST_FAIL
                log(a, "FAILED — $result")
            }
            else -> log(a, "$name · $result")
        }
        pushOverlay()
    }

    // ---------- prompts ----------

    private fun systemPrompt(): String {
        return "You are Fahim Agent, an autonomous agent controlling an Android phone " +
                "through its accessibility service. You get a TASK, the current SCREEN as a " +
                "numbered list of UI elements with their text, type and pixel bounds, the " +
                "result of your last action, and optionally a screenshot. Reply with EXACTLY " +
                "ONE JSON object and nothing else, choosing one action:\n" +
                "{\"action\":\"tap\",\"x\":<int>,\"y\":<int>}\n" +
                "{\"action\":\"tap_text\",\"text\":\"<substring of an element label>\"}\n" +
                "{\"action\":\"type\",\"text\":\"<text to input>\"}\n" +
                "{\"action\":\"swipe\",\"direction\":\"up|down|left|right\"}\n" +
                "{\"action\":\"back\"}\n" +
                "{\"action\":\"home\"}\n" +
                "{\"action\":\"recents\"}\n" +
                "{\"action\":\"open_app\",\"app\":\"<app name or package>\"}\n" +
                "{\"action\":\"search\",\"where\":\"google|youtube|play\",\"query\":\"<query>\"}\n" +
                "{\"action\":\"reply\",\"app\":\"<package hint like com.whatsapp>\",\"contact\":\"<chat name>\",\"message\":\"<message>\"}\n" +
                "{\"action\":\"wait\"}\n" +
                "{\"action\":\"done\",\"summary\":\"<what you accomplished>\"}\n" +
                "{\"action\":\"fail\",\"reason\":\"<why this is impossible>\"}\n" +
                "Rules: one action per reply. Prefer tap_text over raw coordinates. To type " +
                "into a field, tap it first, then type in a later turn. If a keyboard covers " +
                "the screen, you may swipe or press back. Never repeat an action that failed; " +
                "change strategy. open_app only apps that exist on the phone. The reply action " +
                "works only if a chat notification from that app is present; otherwise open " +
                "the app and type instead. If the task is complete, reply done. If you hit " +
                "password, OTP or payment screens, reply fail — those need the human."
    }

    private fun userPrompt(a: AgentState, dump: ScreenProbe.Dump, hasShot: String?): String {
        val sb = StringBuilder()
        sb.append("TASK: ").append(a.task).append('\n')
        sb.append("STEP: ").append(a.step).append(" of ").append(maxSteps).append('\n')
        sb.append("LAST ACTION: ").append(a.lastAction ?: "none yet").append('\n')
        sb.append("LAST RESULT: ").append(a.lastResult ?: "none yet").append('\n')
        sb.append("RECENT HISTORY:\n")
        if (a.history.isEmpty()) sb.append("- (none yet)\n")
        else a.history.forEach { sb.append("- ").append(it).append('\n') }
        sb.append("SCREEN (foreground app: ").append(dump.pkg.ifEmpty { "unknown" })
            .append(", ").append(dump.elems.size).append(" elements):\n")
        sb.append(ScreenProbe.format(dump)).append('\n')
        sb.append("Screenshot: ").append(
            if (hasShot != null && hasShot.isNotBlank()) "attached" else "not available"
        )
        return sb.toString()
    }

    // ---------- gestures (agent-side) ----------

    fun tap(x: Float, y: Float): Boolean {
        val s = svc ?: return false
        return try {
            val path = Path()
            path.moveTo(x, y)
            path.lineTo(x + 0.5f, y + 0.5f)
            val stroke = GestureDescription.StrokeDescription(path, 0, 80)
            s.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Throwable) {
            false
        }
    }

    fun swipeDir(direction: String): Boolean {
        val s = svc ?: return false
        val w = s.resources.displayMetrics.widthPixels.toFloat()
        val h = s.resources.displayMetrics.heightPixels.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val dist = h / 3f
        val target = when (direction.lowercase()) {
            "up" -> Pair(cx, cy - dist)
            "down" -> Pair(cx, cy + dist)
            "left" -> Pair(cx - w / 3f, cy)
            "right" -> Pair(cx + w / 3f, cy)
            else -> Pair(cx, cy - dist)
        }
        return try {
            val path = Path()
            path.moveTo(cx, cy)
            path.lineTo(target.first, target.second)
            val stroke = GestureDescription.StrokeDescription(path, 0, 260)
            s.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Throwable) {
            false
        }
    }

    fun global(action: Int) {
        try {
            svc?.performGlobalAction(action)
        } catch (_: Throwable) {
        }
    }

    fun launchIntent(intent: Intent): Boolean {
        val c = appContext() ?: return false
        return try {
            c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun cursorTo(a: AgentState, x: Float, y: Float) {
        a.x = x
        a.y = y
        a.actionAt = SystemClock.elapsedRealtime()
        pushOverlay()
    }

    // ---------- cursor overlay ----------

    private fun showOverlay() {
        val manager = wm ?: return
        if (overlay != null) return
        val view = AgentOverlayView(this@AgentHub.appContext()!!)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        )
        try {
            manager.addView(view, params)
            overlay = view
        } catch (_: Throwable) {
        }
    }

    private fun removeOverlay() {
        val manager = wm ?: return
        val old = overlay ?: return
        overlay = null
        try {
            manager.removeView(old)
        } catch (_: Throwable) {
        }
    }

    fun pushOverlay() {
        val view = overlay ?: return
        val list = agents.map {
            AgentOverlayView.Cursor(
                color = it.color,
                x = it.x,
                y = it.y,
                actionAt = it.actionAt,
                chip = "A${it.id + 1} ${it.task.take(20)}"
            )
        }
        main.post { view.update(list) }
    }

    // ---------- notifications ----------

    private fun notifyRunning() {
        val c = appContext() ?: return
        val nm = c.getSystemService(NotificationManager::class.java)
        try {
            nm?.createNotificationChannel(
                NotificationChannel(CHANNEL, "Agent status", NotificationManager.IMPORTANCE_LOW)
            )
        } catch (_: Throwable) {
        }
        val open = PendingIntent.getActivity(
            c, 10,
            Intent(c, AgentActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getActivity(
            c, 11,
            Intent(c, AgentActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("stop", true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Fahim Agent — ${agents.size} agent(s) working")
            .setContentText("Tap to open the console, STOP to take back control")
            .setContentIntent(open)
            .addAction(0, "STOP AGENTS", stop)
            .setOngoing(true)
            .build()
        try {
            nm?.notify(NOTIF_ID, notif)
        } catch (_: Throwable) {
        }
    }

    private fun cancelRunningNotification() {
        val c = appContext() ?: return
        try {
            c.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
        } catch (_: Throwable) {
        }
    }

    private fun speak(text: String) {
        if (!speak) return
        try {
            tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "fahim")
        } catch (_: Throwable) {
        }
    }

    private const val CHANNEL = "agent_status"
    private const val NOTIF_ID = 3001
}
