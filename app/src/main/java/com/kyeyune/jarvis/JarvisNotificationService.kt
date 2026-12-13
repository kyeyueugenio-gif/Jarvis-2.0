package com.kyeyune.jarvis

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AppNotificationEntry(
    val appName: String,
    val packageName: String,
    val title: String,
    val body: String,
    val timeFormatted: String,
    val replyAction: Notification.Action?
)

class JarvisNotificationService : NotificationListenerService() {

    companion object {
        var instance: JarvisNotificationService? = null
            private set

        private val allNotifications = LinkedHashMap<String, AppNotificationEntry>()

        fun getLatestSummary(appFilter: String = ""): String {
            val list = allNotifications.values.toList()
            val filtered = if (appFilter.isBlank()) {
                list.takeLast(15)
            } else {
                list.filter {
                    it.appName.contains(appFilter, ignoreCase = true) ||
                    it.packageName.contains(appFilter, ignoreCase = true)
                }.takeLast(10)
            }
            if (filtered.isEmpty()) {
                return if (appFilter.isBlank()) "No recent background notifications."
                else "No recent background updates from $appFilter."
            }
            return filtered.joinToString("\n") {
                "- [${it.appName} | ${it.timeFormatted}] ${it.title}: ${it.body}"
            }
        }

        fun replyToSender(senderQuery: String, replyText: String): Boolean {
            val ctx = instance ?: return false
            val targetMsg = allNotifications.values.toList().lastOrNull {
                it.replyAction != null &&
                (senderQuery.isBlank() || it.title.contains(senderQuery, ignoreCase = true))
            } ?: return false

            val action = targetMsg.replyAction ?: return false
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
        activeNotifications?.forEach { onNotificationPosted(it) }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        instance = null
        requestRebind(ComponentName(this, JarvisNotificationService::class.java))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg == packageName || pkg == "android" || pkg == "com.android.systemui") return

        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
        val text = bigText ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        val appLabel = try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (e: Exception) {
            pkg.substringAfterLast(".")
        }

        val replyAction = sbn.notification.actions?.firstOrNull { action ->
            action.remoteInputs?.any {
                it.resultKey.contains("reply", ignoreCase = true) ||
                it.resultKey.contains("text", ignoreCase = true)
            } == true
        }

        val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(sbn.postTime))
        val key = "${pkg}_${title.lowercase()}"
        allNotifications[key] = AppNotificationEntry(
            appName = appLabel,
            packageName = pkg,
            title = title,
            body = text.take(400),
            timeFormatted = timeStr,
            replyAction = replyAction
        )
    }
}
