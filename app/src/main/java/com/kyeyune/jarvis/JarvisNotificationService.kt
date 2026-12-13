package com.kyeyune.jarvis

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

data class IncomingWhatsAppMessage(
    val sender: String,
    val text: String,
    val timestamp: Long,
    val replyAction: Notification.Action
)

class JarvisNotificationService : NotificationListenerService() {

    companion object {
        var instance: JarvisNotificationService? = null
            private set

        private val recentMessages = LinkedHashMap<String, IncomingWhatsAppMessage>()

        fun getLatestSummary(): String {
            if (recentMessages.isEmpty()) return "No unread WhatsApp messages."
            return recentMessages.values.toList().takeLast(5).joinToString("\n") {
                "- ${it.sender}: ${it.text}"
            }
        }

        fun replyToSender(senderQuery: String, replyText: String): Boolean {
            val ctx = instance ?: return false
            val targetMsg = if (senderQuery.isBlank()) {
                recentMessages.values.lastOrNull()
            } else {
                recentMessages.values.lastOrNull {
                    it.sender.contains(senderQuery, ignoreCase = true)
                }
            } ?: return false

            val action = targetMsg.replyAction
            val remoteInputs = action.remoteInputs ?: return false
            val intent = Intent()
            val bundle = Bundle()
            for (input in remoteInputs) {
                bundle.putCharSequence(input.resultKey, replyText)
            }
            RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)
            return try {
                action.actionIntent.send(ctx, 0, intent)
                true
            } catch (e: PendingIntent.CanceledException) {
                false
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        instance = null
        requestRebind(ComponentName(this, JarvisNotificationService::class.java))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return

        val extras = sbn.notification.extras ?: return
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: return
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: return
        if (sender.equals("WhatsApp", ignoreCase = true)) return

        val replyAction = sbn.notification.actions?.firstOrNull { action ->
            action.remoteInputs?.any {
                it.resultKey.contains("reply", ignoreCase = true) ||
                it.resultKey.contains("text", ignoreCase = true)
            } == true
        } ?: return

        recentMessages[sender.lowercase()] = IncomingWhatsAppMessage(
            sender = sender,
            text = text,
            timestamp = sbn.postTime,
            replyAction = replyAction
        )
    }
}
