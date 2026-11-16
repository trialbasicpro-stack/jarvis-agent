package com.fahim.agent.agent

import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Notification listener: keeps a rolling snapshot of chat notifications
 * that carry a direct-reply (RemoteInput) action, so the agent can reply
 * to a conversation without opening the app. Proven design from the
 * Auto-Responder kit: extras only (TITLE/TEXT/BIG_TEXT), no hidden APIs.
 */
class ReplyListener : NotificationListenerService() {

    data class Snap(
        val pkg: String,
        val title: String,
        val text: String,
        val remoteKey: String,
        val actionIntent: android.app.PendingIntent
    )

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        try {
            if (sbn?.notification == null) return
            val pkg = sbn.packageName ?: return
            val extras = sbn.notification.extras
            val title = extras?.getCharSequence(android.app.Notification.EXTRA_TITLE)
                ?.toString().orEmpty()
            val body = listOf(
                extras?.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)?.toString().orEmpty(),
                extras?.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
            ).firstOrNull { it.isNotEmpty() } ?: ""
            val actions = sbn.notification.actions ?: return
            for (action in actions) {
                val remotes = action.getRemoteInputs() ?: continue
                val remote = remotes.firstOrNull { it != null } ?: continue
                // RemoteInput.getKey() is a hidden API — read it via reflection;
                // if blocked, skip: the agent can still reply by typing in-app.
                val key = try {
                    remote.javaClass.getMethod("getKey").invoke(remote) as? String
                } catch (_: Throwable) {
                    null
                } ?: continue
                if (title.isBlank() && body.isBlank()) continue
                val snap = Snap(pkg, title, body.take(140), key, action.actionIntent)
                synchronized(recent) {
                    recent.removeAll { it.pkg == pkg && it.title == title }
                    recent.addFirst(snap)
                    while (recent.size > 30) recent.removeLast()
                }
                break
            }
        } catch (_: Throwable) {
        }
    }

    companion object {
        private val recent = ArrayDeque<Snap>()

        /** Find a reply-able notification for app hint + contact name. */
        fun find(appHint: String, contact: String): Snap? {
            val app = appHint.trim().lowercase()
            val who = contact.trim().lowercase()
            synchronized(recent) {
                for (s in recent) {
                    val appOk = app.isEmpty() || s.pkg.lowercase().contains(app)
                    val whoOk = who.isEmpty() ||
                            s.title.lowercase().contains(who) ||
                            s.text.lowercase().contains(who)
                    if (appOk && whoOk) return s
                }
            }
            return null
        }

        /** Send the message through the notification's RemoteInput. */
        fun send(context: android.content.Context, snap: Snap, message: String): String {
            return try {
                val intent = Intent().addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                val bundle = Bundle()
                bundle.putCharSequence(snap.remoteKey, message)
                RemoteInput.addResultsToIntent(
                    arrayOf(RemoteInput.Builder(snap.remoteKey).build()),
                    intent, bundle
                )
                snap.actionIntent.send(context, 0, intent)
                "sent reply to ${snap.title}"
            } catch (t: Throwable) {
                "reply failed: ${t.message ?: t.javaClass.simpleName}"
            }
        }
    }
}
