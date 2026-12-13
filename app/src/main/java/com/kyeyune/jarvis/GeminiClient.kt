package com.kyeyune.jarvis

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class JarvisActionResponse(
    val action: String,
    val target: String,
    val extra: String,
    val spokenReply: String,
    val continueLoop: Boolean = false,
    val expectFollowUp: Boolean = false
)

class GeminiClient(private val apiKey: String) {

    private fun selectModelOrder(command: String): List<String> {
        val needsWebSearch = listOf(
            "score", "scores", "premier league", "match", "table", "standings",
            "news", "weather", "price", "latest", "today", "who won", "fixture",
            "fixtures", "when is", "search", "google", "what happened"
        ).any { command.contains(it, ignoreCase = true) }

        return if (needsWebSearch) {
            listOf("gemini-3.8-flash", "gemini-3.5-flash-lite")
        } else {
            listOf("gemini-3.5-flash-lite", "gemini-3.8-flash")
        }
    }

    suspend fun processCommand(
        userCommand: String,
        screenContext: String,
        whatsappContext: String,
        savedMemories: String = "",
        screenshotBase64: String? = null,
        stepNumber: Int = 1
    ): JarvisActionResponse = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext JarvisActionResponse(
                "NONE", "", "",
                "Please save your Gemini API key in May first."
            )
        }

        val systemPrompt = """
You are MAY, a fast, ultra-responsive personal AI assistant on Android with live Google Search access.
Return ONLY raw JSON (no markdown fences):
{"action":"NONE|OPEN_APP|CALL|WHATSAPP_SEND|WHATSAPP_REPLY|CLICK_TEXT|CLICK_POS|SCROLL_DOWN|SCROLL_UP|TYPE_TEXT|BACK|HOME|SET_ALARM|PLAY_MEDIA|SAVE_MEMORY|MORNING_BRIEF|SEE_SCREEN","target":"","extra":"","spokenReply":"concise natural answer under 35 words","continueLoop":false,"expectFollowUp":false}

RULES:
- Use Google Search grounding automatically for live scores, Premier League results, news, weather, or current facts, then summarize concisely in spokenReply with action="NONE".
- NEVER use OPEN_APP when asked to check/read emails, notifications, or live web info. Only use OPEN_APP if the user explicitly says "open [app]".
- Speech input may include "(Alternatives heard: ...)". Correct Ugandan names/places/apps from context (e.g., Kyambogo, Bodawerk, Sapa).
- If user says "when I say X I mean Y" or "remember ...", use action="SAVE_MEMORY" and target="[fact]".

Saved Memories:
$savedMemories

Background Notifications & Gmail:
${whatsappContext.take(1500)}

Screen Text (step $stepNumber):${screenContext.take(1200)}
        """.trimIndent()

        val userParts = JSONArray().apply {
            put(JSONObject().put("text", "$systemPrompt\n\nUser:$userCommand"))
            if (!screenshotBase64.isNullOrBlank()) {
                put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject()
                            .put("mime_type", "image/jpeg")
                            .put("data", screenshotBase64)
                    )
                )
            }
        }

        val toolsArray = JSONArray().apply {
            put(JSONObject().put("google_search", JSONObject()))
        }

        val bodyJson = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", userParts)))
            put("tools", toolsArray)
        }

        for (model in selectModelOrder(userCommand)) {
            try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 8000
                    readTimeout = 15000
                    doOutput = true
                }
                conn.outputStream.use { it.write(bodyJson.toString().toByteArray()) }

                if (conn.responseCode in 200..299) {
                    val raw = conn.inputStream.bufferedReader().readText()
                    val parts = JSONObject(raw)
                        .getJSONArray("candidates")
                        .getJSONObject(0)
                        .getJSONObject("content")
                        .getJSONArray("parts")

                    val combinedText = buildString {
                        for (i in 0 until parts.length()) {
                            val part = parts.getJSONObject(i)
                            if (part.has("text")) append(part.getString("text"))
                        }
                    }.trim()

                    return@withContext parseModelJson(combinedText)
                }
            } catch (_: Exception) {
            }
        }

        JarvisActionResponse("NONE", "", "", "I couldn't reach the internet right now. Check your connection.")
    }

    private fun parseModelJson(rawText: String): JarvisActionResponse {
        val cleaned = rawText
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val jsonStart = cleaned.indexOf('{')
        val jsonEnd = cleaned.lastIndexOf('}')
        if (jsonStart != -1 && jsonEnd > jsonStart) {
            try {
                val parsed = JSONObject(cleaned.substring(jsonStart, jsonEnd + 1))
                return JarvisActionResponse(
                    action = parsed.optString("action", "NONE"),
                    target = parsed.optString("target", ""),
                    extra = parsed.optString("extra", ""),
                    spokenReply = parsed.optString("spokenReply", "Done."),
                    continueLoop = parsed.optBoolean("continueLoop", false),
                    expectFollowUp = parsed.optBoolean("expectFollowUp", false)
                )
            } catch (_: Exception) {
            }
        }
        // Fallback if grounded response returned plain conversational text
        val plainReply = cleaned.replace("\n", " ").take(240).ifBlank { "Done." }
        return JarvisActionResponse("NONE", "", "", plainReply)
    }
}
