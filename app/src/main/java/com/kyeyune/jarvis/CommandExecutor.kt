package com.kyeyune.jarvis

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class CommandExecutor(private val context: Context) {

    private val memory = MayMemoryStore(context)

    private val appAliases = mapOf(
        "youtube" to listOf("com.google.android.youtube", "app.revanced.android.youtube"),
        "whatsapp" to listOf("com.whatsapp"),
        "whatsapp business" to listOf("com.whatsapp.w4b"),
        "wa business" to listOf("com.whatsapp.w4b"),
        "google chat" to listOf("com.google.android.apps.dynamite"),
        "chats" to listOf("com.google.android.apps.dynamite", "com.whatsapp"),
        "keep" to listOf("com.google.android.keep"),
        "keep notes" to listOf("com.google.android.keep"),
        "notes" to listOf("com.google.android.keep", "com.samsung.android.app.notes"),
        "spotify" to listOf("com.spotify.music"),
        "chrome" to listOf("com.android.chrome"),
        "settings" to listOf("com.android.settings"),
        "camera" to listOf("com.sec.android.app.camera", "com.android.camera"),
        "calendar" to listOf("com.google.android.calendar", "com.samsung.android.calendar")
    )

    fun tryLocalFastPath(rawCommand: String): String? {
        val cmd = rawCommand.trim().lowercase()

        if (cmd == "go home" || cmd == "home screen" || cmd == "close app" || cmd == "close the app") {
            AssistantAccessibilityService.instance?.performHome()
            return "Going to the home screen."
        }
        if (cmd == "go back" || cmd == "back") {
            AssistantAccessibilityService.instance?.performBack()
            return "Going back."
        }
        if (cmd == "scroll down" || cmd == "swipe down") {
            val ok = AssistantAccessibilityService.instance?.scrollScreen(forward = true) ?: false
            return if (ok) "Scrolling down." else "Enable Accessibility Service so I can scroll."
        }
        if (cmd == "scroll up" || cmd == "swipe up") {
            val ok = AssistantAccessibilityService.instance?.scrollScreen(forward = false) ?: false
            return if (ok) "Scrolling up." else "Enable Accessibility Service so I can scroll."
        }

        if (cmd.startsWith("open ") && cmd.split(" ").size <= 4) {
            val appName = cmd.removePrefix("open ").trim()
            if (launchAppByName(appName)) {
                return "Opening $appName."
            }
        }

        return null
    }

    fun execute(cmd: MayCommandResponse): String {
        val a11y = AssistantAccessibilityService.instance

        return when (cmd.action.uppercase()) {
            "OPEN_APP" -> {
                if (launchAppByName(cmd.target)) cmd.reply
                else "I couldn't find ${cmd.target} installed on your device."
            }
            "CLICK_TEXT" -> {
                if (a11y == null) return "Please turn on May Accessibility Service first."
                val clicked = a11y.clickNodeByText(cmd.target)
                if (clicked) cmd.reply else "I couldn't find ${cmd.target} on the screen."
            }
            "TYPE_TEXT" -> {
                if (a11y == null) return "Please turn on May Accessibility Service first."
                val typed = a11y.typeText(cmd.text, cmd.target)
                if (typed) cmd.reply else "I couldn't find an active text box to type into."
            }
            "SCROLL" -> {
                if (a11y == null) return "Please turn on May Accessibility Service first."
                val down = !cmd.target.equals("UP", ignoreCase = true)
                a11y.scrollScreen(forward = down)
                cmd.reply
            }
            "BACK" -> {
                a11y?.performBack()
                cmd.reply
            }
            "HOME" -> {
                a11y?.performHome()
                cmd.reply
            }
            "SAVE_MEMORY" -> {
                val note = cmd.text.ifBlank { cmd.target }
                if (note.isNotBlank()) {
                    memory.saveFact(note)
                }
                cmd.reply
            }
            else -> cmd.reply
        }
    }

    fun launchAppByName(rawName: String): Boolean {
        val clean = rawName.trim().lowercase()
        val pm = context.packageManager

        appAliases[clean]?.forEach { pkg ->
            pm.getLaunchIntentForPackage(pkg)?.let { intent ->
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return true
            }
        }

        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        val match = apps.firstOrNull { info ->
            val label = info.loadLabel(pm).toString().lowercase()
            label == clean || label.contains(clean) || clean.contains(label)
        }

        if (match != null) {
            val launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                return true
            }
        }
        return false
    }

    suspend fun fetchGmailBackground(bridgeUrl: String, query: String): String = withContext(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = URL("$bridgeUrl?q=$encoded")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 10000
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }.take(1500)
            } else ""
        } catch (_: Exception) {
            ""
        }
    }
}
