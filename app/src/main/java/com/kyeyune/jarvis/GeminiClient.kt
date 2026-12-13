package com.kyeyune.jarvis

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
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

    companion object {
        private val sharedClient = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private val modelEndpoints = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash"
    )

    private val systemPrompt = """
        You are Jarvis, a fast Android device assistant. Respond ONLY with valid JSON:
        {
          "reply": "Short spoken reply (1 sentence max)",
          "action": "ONE_OF: NONE, OPEN_APP, CALL, WHATSAPP_SEND, WHATSAPP_REPLY, READ_WHATSAPP, SMS, CLICK_TEXT, TYPE_TEXT, SCROLL_DOWN, SCROLL_UP, HOME, BACK, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, SCREENSHOT, FLASHLIGHT_ON, FLASHLIGHT_OFF, WIFI_SETTINGS, BLUETOOTH_SETTINGS, VOLUME_UP, VOLUME_DOWN",
          "target": "Contact name, phone number, app name, or UI text",
          "extra": "Message body for WhatsApp/SMS"
        }
        Rules:
        - If the user says "reply to [name] saying [msg]" or "reply [msg]", use WHATSAPP_REPLY with target="[name]" (or empty for latest sender) and extra="[msg]".
        - If the user says "send WhatsApp to [name/number] saying [msg]" or "message [name] on WhatsApp", use WHATSAPP_SEND with target="[name or number]" and extra="[msg]".
        - If the user asks "any WhatsApp messages?" or "read my WhatsApp", use READ_WHATSAPP and summarize the Recent WhatsApp Messages in "reply".
        - If the user says "call [name or number]", use CALL with target="[name or number]".
    """.trimIndent()

    suspend fun processCommand(
        userCommand: String,
        screenContext: String,
        whatsappContext: String
    ): JarvisResponse = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            return@withContext JarvisResponse("Save your Gemini API key first.", "NONE", "", "")
        }

        val combinedPrompt = """
            Recent WhatsApp Messages:
            $whatsappContext
            
            Screen Text:
            ${screenContext.take(600)}
            
            User Command:
            $userCommand
        """.trimIndent()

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
                put("temperature", 0.1)
                put("maxOutputTokens", 180)
            })
        }

        val bodyJson = payload.toString()
        var lastError = "Unknown API error"

        for (model in modelEndpoints) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
            val request = Request.Builder()
                .url(url)
                .addHeader("x-goog-api-key", cleanKey)
                .addHeader("Content-Type", "application/json")
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            try {
                sharedClient.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        val rawJsonText = JSONObject(bodyStr)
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
                            bodyStr.take(150)
                        }
                        lastError = "HTTP ${response.code} ($model): $exactReason"
                    }
                }
            } catch (e: Exception) {
                lastError = "Network error ($model): ${e.localizedMessage ?: "timeout"}"
            }
        }

        JarvisResponse(lastError, "NONE", "", "")
    }
}
