package com.kyeyune.jarvis

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.net.URLEncoder

class CommandExecutor(private val context: Context) {

    fun execute(response: JarvisResponse): String {
        val service = AssistantAccessibilityService.instance

        return when (response.action.uppercase()) {
            "NONE" -> response.reply

            "OPEN_APP" -> {
                if (launchAppByName(response.target)) {
                    response.reply
                } else {
                    "I couldn't find ${response.target} installed on this device."
                }
            }

            "CALL" -> placeCall(response.target, response.reply)

            "WHATSAPP" -> openWhatsAppMessage(response.target, response.extra, response.reply)

            "SMS" -> openSmsComposer(response.target, response.extra, response.reply)

            "CLICK_TEXT" -> {
                if (service == null) return "Enable Jarvis Accessibility Service first."
                if (service.clickNodeByText(response.target)) response.reply
                else "Couldn't find '${response.target}' on screen."
            }

            "TYPE_TEXT" -> {
                if (service == null) return "Enable Jarvis Accessibility Service first."
                if (service.typeTextIntoFocusedField(response.target)) response.reply
                else "Tap an input field first so I can type into it."
            }

            "SCROLL_DOWN" -> {
                if (service?.scrollScreen(forward = true) == true) response.reply
                else "Unable to scroll down."
            }

            "SCROLL_UP" -> {
                if (service?.scrollScreen(forward = false) == true) response.reply
                else "Unable to scroll up."
            }

            "HOME" -> {
                if (service?.goHome() == true) response.reply else "Enable Accessibility Service."
            }

            "BACK" -> {
                if (service?.goBack() == true) response.reply else "Enable Accessibility Service."
            }

            "RECENTS" -> {
                if (service?.openRecents() == true) response.reply else "Enable Accessibility Service."
            }

            "NOTIFICATIONS" -> {
                if (service?.openNotifications() == true) response.reply else "Enable Accessibility Service."
            }

            "QUICK_SETTINGS" -> {
                if (service?.openQuickSettings() == true) response.reply else "Enable Accessibility Service."
            }

            "SCREENSHOT" -> {
                if (service?.takeScreenshot() == true) response.reply else "Screenshot requires Android 9+ and Accessibility enabled."
            }

            "FLASHLIGHT_ON" -> setFlashlight(true, response.reply)

            "FLASHLIGHT_OFF" -> setFlashlight(false, response.reply)

            "WIFI_SETTINGS" -> {
                openSystemPanel(Settings.Panel.ACTION_WIFI, Settings.ACTION_WIFI_SETTINGS)
                response.reply
            }

            "BLUETOOTH_SETTINGS" -> {
                openSystemSettings(Settings.ACTION_BLUETOOTH_SETTINGS)
                response.reply
            }

            "VOLUME_UP" -> {
                adjustVolume(AudioManager.ADJUST_RAISE)
                response.reply
            }

            "VOLUME_DOWN" -> {
                adjustVolume(AudioManager.ADJUST_LOWER)
                response.reply
            }

            else -> response.reply
        }
    }

    private fun launchAppByName(appName: String): Boolean {
        if (appName.isBlank()) return false
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, 0)
        val match = apps.firstOrNull {
            it.loadLabel(pm).toString().equals(appName, ignoreCase = true)
        } ?: apps.firstOrNull {
            it.loadLabel(pm).toString().contains(appName, ignoreCase = true)
        } ?: return false

        val launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return true
    }

    private fun placeCall(number: String, defaultReply: String): String {
        val clean = number.replace(Regex("[^0-9+]"), "")
        if (clean.isBlank()) return "No valid phone number provided."

        val hasCallPerm = ContextCompat.checkSelfPermission(
            context, Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:$clean")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return defaultReply
    }

    private fun openWhatsAppMessage(phone: String, message: String, defaultReply: String): String {
        val digitsOnly = phone.replace(Regex("[^0-9]"), "")
        val encodedText = URLEncoder.encode(message, "UTF-8")
        val uri = if (digitsOnly.isNotBlank()) {
            Uri.parse("https://api.whatsapp.com/send?phone=$digitsOnly&text=$encodedText")
        } else {
            Uri.parse("https://api.whatsapp.com/send?text=$encodedText")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            defaultReply
        } catch (e: Exception) {
            "WhatsApp is not installed on this device."
        }
    }

    private fun openSmsComposer(phone: String, message: String, defaultReply: String): String {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$phone")).apply {
            putExtra("sms_body", message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return defaultReply
    }

    private fun setFlashlight(enabled: Boolean, defaultReply: String): String {
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cameraManager.cameraIdList.firstOrNull() ?: return "No flash hardware found."
            cameraManager.setTorchMode(cameraId, enabled)
            defaultReply
        } catch (e: Exception) {
            "Unable to toggle flashlight: ${e.localizedMessage}"
        }
    }

    private fun openSystemPanel(panelAction: String, fallbackAction: String) {
        val intent = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            Intent(panelAction)
        } else {
            Intent(fallbackAction)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun openSystemSettings(action: String) {
        val intent = Intent(action).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun adjustVolume(direction: Int) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            direction,
            AudioManager.FLAG_SHOW_UI
        )
    }
}
