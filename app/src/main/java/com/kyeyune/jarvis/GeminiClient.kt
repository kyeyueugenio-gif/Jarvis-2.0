package com.kyeyune.jarvis

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class JarvisResponse(
    val reply: String,
    val action: String,
    val target: String,
    val extra: String
)

class GeminiClient(private val apiKey: String) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // Active 2026 Gemini 3.x models (gemini-2.5-flash was retired Dec 1, 2026)
    private val modelEndpoints = listOf(
        "gemini-3.8-flash",
        "gemini-3.5-flash-lite"
    )

    private val systemPrompt = """
        You are Jarvis, an Android device assistant. Analyze the user's command and the current screen text, then respond ONLY with a JSON object matching this exact schema:
        {
          "reply": "Short, crisp spoken response to the user",
          "action": "ONE_OF: NONE, OPEN_APP, CALL, WHATSAPP, SMS, CLICK_TEXT, TYPE_TEXT, SCROLL_DOWN, SCROLL_UP, HOME, BACK, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, SCREENSHOT, FLASHLIGHT_ON, FLASHLIGHT_OFF, WIFI_SETTINGS, BLUETOOTH_SETTINGS, VOLUME_UP, VOLUME_DOWN",
          "target": "App name, phone number, UI button text to click, or text to type (empty string if not needed)",
          "extra": "Message body for WhatsApp/SMS (empty string if not needed)"
        }
        Rules:
        - Keep "reply" concise (1-2 sentences max) suitable for Text-to-Speech.
        - If the user asks a general question or wants a summary of what's on screen, set "action" to "NONE" and answer in "reply".
        - For "OPEN_APP", put the common app name in "target" (e.g., "YouTube", "WhatsApp", "Spotify", "Chrome").
        - For "WHATSAPP" or "SMS", put phone number (with country code, e.g. +256...) in "target" and message in "extra".
    """.trimIndent()

    suspend fun processCommand(userCommand: String, screenContext: String): JarvisResponse =
        withContext(Dispatchers.IO) {
            val cleanKey = apiKey.trim()
            if (cleanKey.isBlank()) {
                return@withContext JarvisResponse(
                    reply = "Please save your Gemini API key first.",
                    action = "NONE",
                    target = "",
                    extra = ""
                )
            }

            val combinedPrompt = "Current Screen Text:\n$screenContext\n\nUser Command:\n$userCommand"

            val payload = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                })
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", combinedPrompt)))
                }))
                put("generationConfig", JSONObject().apply {
                    put("responseMimeType", "application/json")
                    put("temperature", 0.2)
                })
            }

            val requestBodyBytes = payload.toString()
            var lastError = "Unknown API error"

            for (model in modelEndpoints) {
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
                val request = Request.Builder()
                    .url(url)
                    .addHeader("x-goog-api-key", cleanKey)
                    .addHeader("Content-Type", "application/json")
                    .post(requestBodyBytes.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                try {
                    client.newCall(request).execute().use { response ->
                        val bodyStr = response.body?.string().orEmpty()
                        if (response.isSuccessful) {
                            val root = JSONObject(bodyStr)
                            val rawJsonText = root
                                .getJSONArray("candidates")
                                .getJSONObject(0)
                                .getJSONObject("content")
                                .getJSONArray("parts")
                                .getJSONObject(0)
                                .getString("text")

                            val parsed = JSONObject(rawJsonText)
                            return@withContext JarvisResponse(
                                reply = parsed.optString("reply", "Done."),
                                action = parsed.optString("action", "NONE"),
                                target = parsed.optString("target", ""),
                                extra = parsed.optString("extra", "")
                            )
                        } else {
                            val exactReason = try {
                                JSONObject(bodyStr).getJSONObject("error").getString("message")
                            } catch (e: Exception) {
                                bodyStr.take(180)
                            }
                            lastError = "HTTP ${response.code} ($model): $exactReason"
                        }
                    }
                } catch (e: Exception) {
                    lastError = "Network error ($model): ${e.localizedMessage ?: "unable to reach Gemini"}"
                }
            }

            JarvisResponse(
                reply = lastError,
                action = "NONE",
                target = "",
                extra = ""
            )
        }
}
