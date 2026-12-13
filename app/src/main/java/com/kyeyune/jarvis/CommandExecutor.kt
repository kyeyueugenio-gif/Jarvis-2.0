package com.kyeyune.jarvis

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import java.net.URLEncoder

class CommandExecutor(private val context: Context) {

    private val memory = MayMemoryStore(context)

    fun tryLocalFastPath(rawCommand: String): String? {
        val cmd = rawCommand.trim().lowercase()
        val service = AssistantAccessibilityService.instance

        return when {
            cmd == "go home" || cmd == "home" -> if (service?.goHome() == true) "Heading home." else null
            cmd == "go back" || cmd == "back" -> if (service?.goBack() == true) "Going back." else null
            cmd == "recents" || cmd == "recent apps" -> if (service?.openRecents() == true) "Opening recent apps." else null
            cmd == "notifications" -> if (service?.openNotifications() == true) "Opening notifications." else null
            cmd == "scroll" || cmd.contains("scroll down") || cmd.contains("scroll through") || cmd == "next video" -> {
                if (service?.performSwipeGesture(true) == true) "Scrolling." else "Enable Accessibility first."
            }
            cmd.contains("scroll up") || cmd == "previous video" -> {
                if (service?.performSwipeGesture(false) == true) "Scrolling up." else "Enable Accessibility first."
            }
            cmd.contains("play first") || cmd.contains("play the first") -> {
                if (service?.clickItemByPosition(1) == true) "Playing first video." else null
            }
            cmd.contains("play second") || cmd.contains("play the second") -> {
                if (service?.clickItemByPosition(2) == true) "Playing second video." else null
            }
            cmd.startsWith("play ") && service != null -> {
                val title = rawCommand.trim().substring(5).removePrefix("that ").removePrefix("the ").trim()
                if (title.isBlank() || title == "video" || title == "this") {
                    if (service.clickItemByPosition(1)) "Playing video." else null
                } else {
                    if (service.clickNodeByText(title)) "Playing $title." else null
                }
            }
            cmd == "pause" || cmd == "pause music" || cmd == "resume music" || cmd == "play music" -> {
                sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); "Toggled playback."
            }
            cmd == "next track" || cmd == "next song" || cmd == "skip song" -> {
                sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT); "Skipping track."
            }
            cmd == "previous track" || cmd == "previous song" -> {
                sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS); "Previous track."
            }
            cmd.contains("morning brief") -> memory.buildMorningBrief()
            cmd.contains("work mode") || cmd.contains("work protocol") -> activateWorkProtocol()
            cmd.contains("night mode") || cmd.contains("night protocol") -> activateNightProtocol()
            cmd.contains("flashlight on") || cmd.contains("torch on") -> setFlashlight(true, "Flashlight on.")
            cmd.contains("flashlight off") || cmd.contains("torch off") -> setFlashlight(false, "Flashlight off.")
            cmd == "volume up" -> { adjustVolume(AudioManager.ADJUST_RAISE); "Volume up." }
            cmd == "volume down" -> { adjustVolume(AudioManager.ADJUST_LOWER); "Volume down." }
            cmd.startsWith("open ") && !cmd.contains(" and ") -> {
                val appName = rawCommand.trim().substring(5).trim()
                if (launchAppByName(appName)) "Opening $appName." else null
            }
            else -> null
        }
    }

    fun execute(response: MayResponse): String {
        val service = AssistantAccessibilityService.instance

        return when (response.action.uppercase()) {
            "NONE", "READ_WHATSAPP", "SEE_SCREEN" -> response.reply
            "OPEN_APP" -> if (launchAppByName(response.target)) response.reply else "Couldn't find ${response.target}."
            "CALL" -> placeCall(response.target, response.reply)
            "WHATSAPP_SEND", "WHATSAPP" -> openWhatsAppAndAutoSend(response.target, response.extra, response.reply)
            "WHATSAPP_REPLY" -> {
                if (JarvisNotificationService.instance == null) {
                    return "Enable May Notification Access so I can reply to WhatsApp messages."
                }
                if (JarvisNotificationService.replyToSender(response.target, response.extra)) {
                    response.reply
                } else {
                    "No recent WhatsApp notification found from ${response.target.ifBlank { "anyone" }}."
                }
            }
            "SMS" -> openSmsComposer(response.target, response.extra, response.reply)
            "CLICK_TEXT" -> {
                if (service == null) return "Enable Accessibility first."
                if (service.clickNodeByText(response.target)) response.reply else "Couldn't find '${response.target}'."
            }
            "PLAY_INDEX" -> {
                val idx = response.target.toIntOrNull() ?: 1
                if (service?.clickItemByPosition(idx) == true) response.reply else "Couldn't tap item $idx."
            }
            "TYPE_TEXT" -> {
                if (service == null) return "Enable Accessibility first."
                if (service.findAndTypeText(response.target)) response.reply else "Couldn't find a text input field."
            }
            "SCROLL_DOWN" -> if (service?.scrollScreen(true) == true) response.reply else "Unable to scroll down."
            "SCROLL_UP" -> if (service?.scrollScreen(false) == true) response.reply else "Unable to scroll up."
            "HOME" -> if (service?.goHome() == true) response.reply else "Enable Accessibility."
            "BACK" -> if (service?.goBack() == true) response.reply else "Enable Accessibility."
            "RECENTS" -> if (service?.openRecents() == true) response.reply else "Enable Accessibility."
            "NOTIFICATIONS" -> if (service?.openNotifications() == true) response.reply else "Enable Accessibility."
            "QUICK_SETTINGS" -> if (service?.openQuickSettings() == true) response.reply else "Enable Accessibility."
            "SCREENSHOT" -> if (service?.takeScreenshotAction() == true) response.reply else "Enable Accessibility."
            "SET_ALARM" -> setSystemAlarm(response.target, response.reply)
            "SET_TIMER" -> setSystemTimer(response.extra, response.reply)
            "MEDIA_PLAY_PAUSE" -> { sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); response.reply }
            "MEDIA_NEXT" -> { sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT); response.reply }
            "MEDIA_PREV" -> { sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS); response.reply }
            "BRIGHTNESS_UP" -> { adjustBrightness(220); response.reply }
            "BRIGHTNESS_DOWN" -> { adjustBrightness(40); response.reply }
            "DND_ON" -> { setDoNotDisturb(true); response.reply }
            "DND_OFF" -> { setDoNotDisturb(false); response.reply }
            "SAVE_MEMORY" -> { memory.saveFact(response.extra.ifBlank { response.target }); response.reply }
            "MORNING_BRIEF" -> memory.buildMorningBrief()
            "PROTOCOL_WORK" -> activateWorkProtocol()
            "PROTOCOL_NIGHT" -> activateNightProtocol()
            "FLASHLIGHT_ON" -> setFlashlight(true, response.reply)
            "FLASHLIGHT_OFF" -> setFlashlight(false, response.reply)
            "WIFI_SETTINGS" -> { openSystemPanel(Settings.Panel.ACTION_WIFI, Settings.ACTION_WIFI_SETTINGS); response.reply }
            "BLUETOOTH_SETTINGS" -> { openSystemSettings(Settings.ACTION_BLUETOOTH_SETTINGS); response.reply }
            "VOLUME_UP" -> { adjustVolume(AudioManager.ADJUST_RAISE); response.reply }
            "VOLUME_DOWN" -> { adjustVolume(AudioManager.ADJUST_LOWER); response.reply }
            else -> response.reply
        }
    }

    private fun activateWorkProtocol(): String {
        setDoNotDisturb(true)
        adjustBrightness(170)
        val wa = JarvisNotificationService.getLatestSummary()
        return "Work protocol engaged. Do Not Disturb is active, brightness set to 65 percent. $wa"
    }

    private fun activateNightProtocol(): String {
        adjustBrightness(25)
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 2, 0)
        return "Night protocol engaged. Screen dimmed and media volume lowered. Have a good night."
    }

    private fun setSystemAlarm(time24: String, defaultReply: String): String {
        val parts = time24.split(":")
        val hour = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: 7
        val minute = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            defaultReply
        } catch (e: Exception) {
            "Unable to set alarm on this device."
        }
    }

    private fun setSystemTimer(minutesStr: String, defaultReply: String): String {
        val mins = minutesStr.replace(Regex("[^0-9]"), "").toIntOrNull() ?: 5
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, mins * 60)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            defaultReply
        } catch (e: Exception) {
            "Unable to start timer."
        }
    }

    private fun sendMediaKey(keyCode: Int) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun adjustBrightness(level: Int) {
        if (Settings.System.canWrite(context)) {
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, level.coerceIn(10, 255))
        } else {
            val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    private fun setDoNotDisturb(enable: Boolean) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.isNotificationPolicyAccessGranted) {
            nm.setInterruptionFilter(
                if (enable) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else NotificationManager.INTERRUPTION_FILTER_ALL
            )
        } else {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }

    private fun openWhatsAppAndAutoSend(target: String, message: String, defaultReply: String): String {
        val number = resolvePhoneNumber(target).replace("+", "")
        val encodedText = URLEncoder.encode(message, "UTF-8")
        val uri = if (number.isNotBlank()) {
            Uri.parse("https://api.whatsapp.com/send?phone=$number&text=$encodedText")
        } else {
            Uri.parse("https://api.whatsapp.com/send?text=$encodedText")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.whatsapp")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            if (number.isNotBlank()) {
                Handler(Looper.getMainLooper()).postDelayed({
                    AssistantAccessibilityService.instance?.clickNodeByText("Send")
                }, 1600L)
            }
            defaultReply
        } catch (e: Exception) {
            "WhatsApp is not installed."
        }
    }

    private fun resolvePhoneNumber(nameOrNumber: String): String {
        val digits = nameOrNumber.replace(Regex("[^0-9+]"), "")
        if (digits.length >= 7) return digits
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return ""

        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
        context.contentResolver.query(
            uri,
            projection,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%${nameOrNumber.trim()}%"),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val raw = cursor.getString(1) ?: ""
                val clean = raw.replace(Regex("[^0-9+]"), "")
                return if (clean.startsWith("0") && clean.length == 10) "+256" + clean.substring(1) else clean
            }
        }
        return ""
    }

    private fun launchAppByName(appName: String): Boolean {
        if (appName.isBlank()) return false
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val apps = pm.queryIntentActivities(mainIntent, 0)
        val match = apps.firstOrNull { it.loadLabel(pm).toString().equals(appName, ignoreCase = true) }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().contains(appName, ignoreCase = true) }
            ?: return false

        val launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return true
    }

    private fun placeCall(target: String, defaultReply: String): String {
        val number = resolvePhoneNumber(target)
        if (number.isBlank()) return "Couldn't find a phone number for $target."
        val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
        context.startActivity(Intent(action, Uri.parse("tel:$number")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        return defaultReply
    }

    private fun openSmsComposer(target: String, message: String, defaultReply: String): String {
        val number = resolvePhoneNumber(target).ifBlank { target }
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number")).apply {
            putExtra("sms_body", message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return defaultReply
    }

    private fun setFlashlight(enabled: Boolean, defaultReply: String): String {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull() ?: return "No flash found."
            cm.setTorchMode(id, enabled)
            defaultReply
        } catch (e: Exception) {
            "Unable to toggle flashlight."
        }
    }

    private fun openSystemPanel(panelAction: String, fallbackAction: String) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(panelAction) else Intent(fallbackAction)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun openSystemSettings(action: String) {
        context.startActivity(Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }

    private fun adjustVolume(direction: Int) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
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
 }
}
