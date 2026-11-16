package com.fahim.agent.agent

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

/**
 * Executes one parsed model action. Returns a short human summary that
 * becomes the agent's feedback for its next step.
 */
object Actions {

    /** Text we refuse to type or send — those decisions belong to the human. */
    private val GUARD = Regex(
        "(?i)(password|passwd|otp|one[- ]time|payment|pay now|checkout|credit card|cvv|bank transfer)"
    )

    fun execute(action: JSONObject, hub: AgentHub, a: AgentHub.AgentState): String {
        val name = action.optString("action")
        return when (name) {
            "tap" -> doTap(action, hub, a)
            "tap_text" -> doTapText(action, hub, a)
            "type" -> doType(action, hub, a)
            "swipe" -> {
                val d = action.optString("direction", "up")
                if (hub.swipeDir(d)) "swiped $d" else "gesture failed"
            }
            "back" -> {
                hub.global(AccessibilityService.GLOBAL_ACTION_BACK)
                "back"
            }
            "home" -> {
                hub.global(AccessibilityService.GLOBAL_ACTION_HOME)
                "home"
            }
            "recents" -> {
                hub.global(AccessibilityService.GLOBAL_ACTION_RECENTS)
                "recents"
            }
            "open_app" -> openApp(hub, action.optString("app"))
            "search" -> doSearch(hub, action)
            "reply" -> doReply(hub, action)
            "wait" -> "waited"
            "done" -> action.optString("summary", "task complete").ifEmpty { "task complete" }
            "fail" -> action.optString("reason", "agent gave up").ifEmpty { "agent gave up" }
            else -> "unknown action: $name"
        }
    }

    private fun doTap(action: JSONObject, hub: AgentHub, a: AgentHub.AgentState): String {
        val xRaw = action.optDouble("x")
        val yRaw = action.optDouble("y")
        if (xRaw.isNaN() || yRaw.isNaN()) return "missing x/y"
        val x = xRaw.toFloat()
        val y = yRaw.toFloat()
        return if (hub.tap(x, y)) {
            hub.cursorTo(a, x, y)
            "tapped (${x.toInt()}, ${y.toInt()})"
        } else "gesture failed"
    }

    private fun doTapText(action: JSONObject, hub: AgentHub, a: AgentHub.AgentState): String {
        val needle = action.optString("text")
        if (needle.isBlank()) return "missing text"
        val dump = ScreenProbe.dump(hub.service() ?: return "service gone") ?: return "no window"
        val el = ScreenProbe.findByText(dump, needle)
        if (el == null) return "no element matching \"${needle.take(40)}\""
        val cx = (el.x1 + el.x2) / 2f
        val cy = (el.y1 + el.y2) / 2f
        return if (hub.tap(cx, cy)) {
            hub.cursorTo(a, cx, cy)
            "tapped \"${needle.take(40)}\""
        } else "gesture failed"
    }

    private fun doType(action: JSONObject, hub: AgentHub, a: AgentHub.AgentState): String {
        val text = action.optString("text")
        if (text.isEmpty()) return "no text given"
        if (GUARD.containsMatchIn(text)) return "refused — sensitive text needs the human"
        val service = hub.service() ?: return "service gone"
        val node = try {
            service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (_: Throwable) {
            null
        }
        if (node == null) return "no focused text field — tap a field first"
        if (node.isPassword) return "refused — password fields stay human"
        return try {
            val bundle = Bundle()
            bundle.putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text
            )
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 0) hub.cursorTo(a, rect.exactCenterX(), rect.exactCenterY())
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)
            if (ok) "typed ${text.length} chars" else "field did not accept text"
        } catch (t: Throwable) {
            "type failed: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun openApp(hub: AgentHub, app: String): String {
        val needle = app.trim().lowercase()
        if (needle.isEmpty()) return "no app named"
        val ctx = hub.appContext() ?: return "service gone"
        return try {
            val pm = ctx.packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val list = pm.queryIntentActivities(launcher, 0)
            val byContains = list.filter {
                it.loadLabel(pm).toString().lowercase().contains(needle) ||
                        it.activityInfo.packageName.lowercase().contains(needle)
            }
            val byExact = list.filter {
                it.activityInfo.packageName.lowercase() == needle
            }
            val target = (byExact + byContains).firstOrNull()
            if (target == null) {
                "app \"$app\" not found on this phone"
            } else {
                val launch = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(
                        target.activityInfo.packageName,
                        target.activityInfo.name
                    )
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(launch)
                "opened ${target.loadLabel(pm)} (${target.activityInfo.packageName})"
            }
        } catch (t: Throwable) {
            "open failed: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun doSearch(hub: AgentHub, action: JSONObject): String {
        val q = action.optString("query")
        if (q.isBlank()) return "no search query"
        val where = action.optString("where", "google").lowercase()
        val ctx = hub.appContext() ?: return "service gone"
        val enc = Uri.encode(q)
        return try {
            val intent = when (where) {
                "youtube" -> Intent(Intent.ACTION_VIEW, Uri.parse(
                    "https://www.youtube.com/results?search_query=$enc"))
                "play" -> Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$enc"))
                else -> {
                    val i = Intent(Intent.ACTION_WEB_SEARCH)
                    i.putExtra("query", q)
                    i
                }
            }
            if (hub.launchIntent(intent)) "searched $where for \"$q\"" else {
                if (where == "google") {
                    if (hub.launchIntent(
                            Intent(Intent.ACTION_VIEW, Uri.parse(
                                "https://www.google.com/search?q=$enc")))
                    ) "searched google for \"$q\"" else "search failed"
                } else "search failed"
            }
        } catch (t: Throwable) {
            "search failed: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun doReply(hub: AgentHub, action: JSONObject): String {
        val app = action.optString("app")
        val contact = action.optString("contact")
        val message = action.optString("message")
        if (message.isBlank()) return "no message to send"
        if (GUARD.containsMatchIn(message)) return "refused — sending this needs the human"
        val snap = ReplyListener.find(app, contact)
            ?: return "no reply-able chat notification for \"$contact\" — open the app and type instead"
        return ReplyListener.send(hub.appContext() ?: return "service gone", snap, message)
    }
}
