package com.kyeyune.jarvis

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.view.KeyEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CommandExecutor(private val context: Context) {

    private val memory = MayMemoryStore(context)

    fun tryLocalFastPath(rawCommand: String): String? {
        val cmd = rawCommand.trim().lowercase()

        if (cmd in listOf("time", "what time is it", "tell me the time")) {
            val time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
            return "It is $time."
        }
        if (cmd in listOf("date", "what is the date", "what's today's date", "today's date")) {
            val date = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault()).format(Date())
            return "Today is $date."
        }
        if (cmd.contains("battery")) {
            return "Battery is at ${memory.getBatteryLevel()} percent."
        }
        if (cmd in listOf("scroll down", "swipe down")) {
            val ok = AssistantAccessibilityService.instance?.scrollDown() == true
            return if (ok) "Scrolled down." else "Enable Accessibility Service first."
        }
        if (cmd in listOf("scroll up", "swipe up")) {
            val ok = AssistantAccessibilityService.instance?.scrollUp() == true
            return if (ok) "Scrolled up." else "Enable Accessibility Service first."
        }
        if (cmd in listOf("go back", "back")) {
            val ok = AssistantAccessibilityService.instance?.pressBack() == true
            return if (ok) "Going back." else "Enable Accessibility Service first."
        }
        if (cmd in listOf("go home", "home screen")) {
            val ok = AssistantAccessibilityService.instance?.pressHome() == true
            return if (ok) "Home screen." else "Enable Accessibility Service first."
        }
        if (cmd in listOf("pause", "play", "pause music", "resume music", "play music")) {
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            return "Toggled playback."
        }
        if (cmd in listOf("next track", "next song", "skip song")) {
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            return "Skipped to next track."
        }
        if (cmd.contains("morning brief") || cmd.contains("brief me")) {
            return memory.buildMorningBrief(JarvisNotificationService.getLatestSummary())
        }
        return null
    }

    fun execute(response: JarvisActionResponse): String {
        val a11y = AssistantAccessibilityService.instance
        when (response.action.uppercase()) {
            "OPEN_APP" -> {
                if (!openAppByName(response.target)) {
                    return "I could not find an app named ${response.target}."
                }
            }
            "CALL" -> {
                val number = resolvePhoneNumber(response.target)
                    ?: return "Could not find a phone number for ${response.target}."
                val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$number")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
            "WHATSAPP_SEND" -> {
                val number = resolvePhoneNumber(response.target)
                    ?: return "Could not find ${response.target} in contacts."
                val cleanNumber = number.replace("[^0-9+]".toRegex(), "")
                val encoded = Uri.encode(response.extra)
                val uri = Uri.parse("https://api.whatsapp.com/send?phone=$cleanNumber&text=$encoded")
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    setPackage("com.whatsapp")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
            "WHATSAPP_REPLY" -> {
                val sent = JarvisNotificationService.replyToSender(response.target, response.extra)
                if (!sent) {
                    return "No active notification reply found for ${response.target}. Make sure App Listener is enabled."
                }
            }
            "CLICK_TEXT" -> {
                if (a11y == null) return "Please enable May Accessibility Service first."
                if (!a11y.clickByText(response.target)) {
                    return "Could not find '${response.target}' on screen."
                }
            }
            "CLICK_POS" -> {
                if (a11y == null) return "Please enable May Accessibility Service first."
                if (!a11y.clickByPosition(response.target)) {
                    return "Could not find position '${response.target}' on screen."
                }
            }
            "SCROLL_DOWN" -> {
                if (a11y == null) return "Please enable May Accessibility Service first."
                a11y.scrollDown()
            }
            "SCROLL_UP" -> {
                if (a11y == null) return "Please enable May Accessibility Service first."
                a11y.scrollUp()
            }
            "TYPE_TEXT" -> {
                if (a11y == null) return "Please enable May Accessibility Service first."
                if (!a11y.typeIntoFocusedField(response.target)) {
                    return "No active text box found to type into."
                }
            }
            "BACK" -> a11y?.pressBack()
            "HOME" -> a11y?.pressHome()
            "SET_ALARM" -> {
                val parts = response.target.split(":")
                val hour = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: 7
                val min = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
                val label = response.extra.ifBlank { "May Alarm" }
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, min)
                    putExtra(AlarmClock.EXTRA_MESSAGE, label)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
            "PLAY_MEDIA" -> {
                val cmd = response.target.lowercase()
                when {
                    cmd.contains("next") -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                    cmd.contains("prev") -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                    else -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                }
            }
            "SAVE_MEMORY" -> {
                if (response.target.isNotBlank()) {
                    memory.saveFact(response.target)
                }
            }
            "MORNING_BRIEF" -> {
                return memory.buildMorningBrief(JarvisNotificationService.getLatestSummary())
            }
            "NONE", "SEE_SCREEN" -> {
                // Handled directly by Gemini's spokenReply or vision loop
            }
        }
        return response.spokenReply
    }

    suspend fun fetchGmailBackground(bridgeUrl: String, userCommand: String): String = withContext(Dispatchers.IO) {
        try {
            val cleanQuery = userCommand
                .replace("hey may", "", ignoreCase = true)
                .replace("check my emails", "is:unread", ignoreCase = true)
                .replace("read my emails", "is:unread", ignoreCase = true)
                .replace("unread emails", "is:unread", ignoreCase = true)
                .replace("emails from", "from:", ignoreCase = true)
                .replace("email from", "from:", ignoreCase = true)
                .trim()
                .ifBlank { "is:unread" }

            val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
            val sep = if (bridgeUrl.contains("?")) "&" else "?"
            val fullUrl = "$bridgeUrl${sep}q=$encoded"
            val conn = URL(fullUrl).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.inputStream.bufferedReader().readText().take(2000)
        } catch (e: Exception) {
            "Could not fetch live Gmail inbox: ${e.message}"
        }
    }

    private fun sendMediaKey(keyCode: Int) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun openAppByName(appName: String): Boolean {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        val match = apps.firstOrNull {
            it.loadLabel(pm).toString().contains(appName, ignoreCase = true)
        } ?: return false

        val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launch)
        return true
    }

    private fun resolvePhoneNumber(query: String): String? {
        if (query.any { it.isDigit() } && query.count { it.isDigit() } >= 7) {
            return query
        }
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIdx) ?: continue
                if (name.contains(query, ignoreCase = true)) {
                    return cursor.getString(numIdx)
                }
            }
        }
        return null
    }
}
