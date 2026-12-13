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

data class MayResponse(
    val reply: String,
    val action: String,
    val target: String,
    val extra: String,
    val expectFollowUp: Boolean = false,
    val continueLoop: Boolean = false
)

class GeminiClient(private val apiKey: String) {

    companion object {
        private val sharedClient = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private val modelEndpoints = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash"
    )

    private val systemPrompt = """
        You are May, Tony Stark's personal AI assistant on Android—witty, sharp, concise, and proactive.
        Respond ONLY with valid JSON:
        {
          "reply": "Short spoken response (1-2 sentences max)",
          "action": "ONE_OF: NONE, OPEN_APP, CALL, WHATSAPP_SEND, WHATSAPP_REPLY, READ_WHATSAPP, SMS, CLICK_TEXT, PLAY_INDEX, TYPE_TEXT, SCROLL_DOWN, SCROLL_UP, HOME, BACK, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, SCREENSHOT, SEE_SCREEN, SET_ALARM, SET_TIMER, MEDIA_PLAY_PAUSE, MEDIA_NEXT, MEDIA_PREV, BRIGHTNESS_UP, BRIGHTNESS_DOWN, DND_ON, DND_OFF, SAVE_MEMORY, MORNING_BRIEF, PROTOCOL_WORK, PROTOCOL_NIGHT, FLASHLIGHT_ON, FLASHLIGHT_OFF, WIFI_SETTINGS, BLUETOOTH_SETTINGS, VOLUME_UP, VOLUME_DOWN",
          "target": "Contact name, phone number, app name, UI text, video index (1/2/3), or time (HH:MM)",
          "extra": "Message body, memory fact, or timer minutes",
          "expectFollowUp": false,
          "continueLoop": false
        }
        Rules:
        - If the user asks "what am I looking at?", "read my screen", or "summarize this", and no screenshot was attached yet, set action="SEE_SCREEN" and continueLoop=true. If a screenshot IS attached, answer directly in "reply" with action="NONE".
        - For multi-step on-screen tasks (e.g. "search YouTube for F1 and play the first video"), do one UI action at a time (OPEN_APP -> CLICK_TEXT "Search" -> TYPE_TEXT -> PLAY_INDEX "1") and set continueLoop=true until the final step finishes.
        - If user says "remember [fact]", use SAVE_MEMORY with extra="[fact]".
        - If user says "wake me up at 6:30 AM" or "set alarm for 7:00", use SET_ALARM with target="06:30" (24h format).
        - If user says "set timer for 10 minutes", use SET_TIMER with extra="10".
        - If user asks a question or you need confirmation ("Should I send it?"), set expectFollowUp=true so May keeps listening.
    """.trimIndent()

    suspend fun processCommand(
        userCommand: String,
        screenContext: String,
        whatsappContext: String,
        savedMemories: String,
        screenshotBase64: String? = null,
        stepNumber: Int = 1
    ): MayResponse = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            return@withContext MayResponse("Please save your Gemini API key first.", "NONE", "", "")
        }

        val combinedPrompt = """
            Step: $stepNumber of 3
            Saved User Memories:
            $savedMemories
            
            Recent WhatsApp Messages:
            $whatsappContext
            
            Visible Screen Text:
            ${screenContext.take(700)}
            
            User Command:
            $userCommand
        """.trimIndent()

        val partsArray = JSONArray().apply {
            put(JSONObject().put("text", combinedPrompt))
            if (!screenshotBase64.isNullOrBlank()) {
                put(JSONObject().apply {
                    put("inlineData", JSONObject().apply {
                        put("mimeType", "image/jpeg")
                        put("data", screenshotBase64)
                    })
                })
            }
        }

        val payload = JSONObject().apply {
            put("systemInstruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            })
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", partsArray)
            }))
            put("generationConfig", JSONObject().apply {
                put("responseMimeType", "application/json")
                put("temperature", 0.15)
                put("maxOutputTokens", 220)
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
                        return@withContext MayResponse(
                            reply = parsed.optString("reply", "Done."),
                            action = parsed.optString("action", "NONE"),
                            target = parsed.optString("target", ""),
                            extra = parsed.optString("extra", ""),
                            expectFollowUp = parsed.optBoolean("expectFollowUp", false),
                            continueLoop = parsed.optBoolean("continueLoop", false)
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

        MayResponse(lastError, "NONE", "", "")
    }
}
