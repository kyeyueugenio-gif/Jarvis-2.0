package com.kyeyune.jarvis

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.net.URLEncoder

class CommandExecutor(private val context: Context) {

    fun tryLocalFastPath(rawCommand: String): String? {
        val cmd = rawCommand.trim().lowercase()
        val service = AssistantAccessibilityService.instance

        return when {
            cmd == "go home" || cmd == "home" -> {
                if (service?.goHome() == true) "Going home." else null
            }
            cmd == "go back" || cmd == "back" -> {
                if (service?.goBack() == true) "Going back." else null
            }
            cmd == "recents" || cmd == "recent apps" -> {
                if (service?.openRecents() == true) "Opening recent apps." else null
            }
            cmd == "notifications" || cmd == "open notifications" -> {
                if (service?.openNotifications() == true) "Opening notifications." else null
            }
            cmd == "scroll" || cmd.contains("scroll down") || cmd.contains("scroll through") || cmd == "next video" -> {
                if (service?.performSwipeGesture(true) == true) "Scrolling." else "Enable Accessibility Service."
            }
            cmd.contains("scroll up") || cmd == "previous video" -> {
                if (service?.performSwipeGesture(false) == true) "Scrolling up." else "Enable Accessibility Service."
            }
            cmd.contains("play first") || cmd.contains("play the first") || cmd.contains("play top video") -> {
                if (service?.clickItemByPosition(1) == true) "Playing first video." else "Couldn't tap video."
            }
            cmd.contains("play second") || cmd.contains("play the second") -> {
                if (service?.clickItemByPosition(2) == true) "Playing second video." else "Couldn't tap video."
            }
            cmd.startsWith("play ") && service != null -> {
                val title = rawCommand.trim().substring(5).removePrefix("that ").removePrefix("the ").trim()
                if (title.isBlank() || title == "video" || title == "this") {
                    if (service.clickItemByPosition(1)) "Playing video." else null
                } else {
                    if (service.clickNodeByText(title)) "Playing $title." else null
                }
            }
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

    fun execute(response: JarvisResponse): String {
        val service = AssistantAccessibilityService.instance

        return when (response.action.uppercase()) {
            "NONE", "READ_WHATSAPP" -> response.reply

            "OPEN_APP" -> if (launchAppByName(response.target)) response.reply else "Couldn't find ${response.target}."

            "CALL" -> placeCall(response.target, response.reply)

            "WHATSAPP_SEND", "WHATSAPP" -> openWhatsAppMessage(response.target, response.extra, response.reply)

            "WHATSAPP_REPLY" -> {
                if (JarvisNotificationService.instance == null) {
                    return "Enable Jarvis Notification Access so I can reply to WhatsApp messages."
                }
                if (JarvisNotificationService.replyToSender(response.target, response.extra)) {
                    response.reply
                } else {
                    "No recent WhatsApp notification found from ${response.target.ifBlank { "anyone" }} to reply to."
                }
            }

            "SMS" -> openSmsComposer(response.target, response.extra, response.reply)

            "CLICK_TEXT" -> {
                if (service == null) return "Enable Accessibility Service first."
                if (service.clickNodeByText(response.target)) response.reply else "Couldn't find '${response.target}'."
            }

            "TYPE_TEXT" -> {
                if (service == null) return "Enable Accessibility Service first."
                if (service.typeTextIntoFocusedField(response.target)) response.reply else "Tap an input field first."
            }

            "SCROLL_DOWN" -> if (service?.scrollScreen(true) == true) response.reply else "Unable to scroll down."
            "SCROLL_UP" -> if (service?.scrollScreen(false) == true) response.reply else "Unable to scroll up."
            "HOME" -> if (service?.goHome() == true) response.reply else "Enable Accessibility Service."
            "BACK" -> if (service?.goBack() == true) response.reply else "Enable Accessibility Service."
            "RECENTS" -> if (service?.openRecents() == true) response.reply else "Enable Accessibility Service."
            "NOTIFICATIONS" -> if (service?.openNotifications() == true) response.reply else "Enable Accessibility Service."
            "QUICK_SETTINGS" -> if (service?.openQuickSettings() == true) response.reply else "Enable Accessibility Service."
            "SCREENSHOT" -> if (service?.takeScreenshot() == true) response.reply else "Enable Accessibility Service."
            "FLASHLIGHT_ON" -> setFlashlight(true, response.reply)
            "FLASHLIGHT_OFF" -> setFlashlight(false, response.reply)
            "WIFI_SETTINGS" -> { openSystemPanel(Settings.Panel.ACTION_WIFI, Settings.ACTION_WIFI_SETTINGS); response.reply }
            "BLUETOOTH_SETTINGS" -> { openSystemSettings(Settings.ACTION_BLUETOOTH_SETTINGS); response.reply }
            "VOLUME_UP" -> { adjustVolume(AudioManager.ADJUST_RAISE); response.reply }
            "VOLUME_DOWN" -> { adjustVolume(AudioManager.ADJUST_LOWER); response.reply }
            else -> response.reply
        }
    }

    private fun resolvePhoneNumber(nameOrNumber: String): String {
        val digits = nameOrNumber.replace(Regex("[^0-9+]"), "")
        if (digits.length >= 7) return digits

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return ""
        }

        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        context.contentResolver.query(
            uri,
            projection,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%${nameOrNumber.trim()}%"),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val raw = cursor.getString(1) ?: ""
                return normalizeUgandaNumber(raw)
            }
        }
        return ""
    }

    private fun normalizeUgandaNumber(raw: String): String {
        val clean = raw.replace(Regex("[^0-9+]"), "")
        return if (clean.startsWith("0") && clean.length == 10) {
            "+256" + clean.substring(1)
        } else {
            clean
        }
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
        if (number.isBlank()) return "Couldn't find a phone number for $target. Grant Contacts permission or say the number."

        val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:$number")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        context.startActivity(intent)
        return defaultReply
    }

    private fun openWhatsAppMessage(target: String, message: String, defaultReply: String): String {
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
            defaultReply
        } catch (e: Exception) {
            "WhatsApp is not installed."
        }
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
        val intent = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) Intent(panelAction) else Intent(fallbackAction)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun openSystemSettings(action: String) {
        context.startActivity(Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }

    private fun adjustVolume(direction: Int) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
    }
}
