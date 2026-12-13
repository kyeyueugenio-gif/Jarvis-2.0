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

    private fun needsWebSearch(command: String): Boolean {
        return listOf(
            "score", "scores", "premier league", "match", "table", "standings",
            "news", "weather", "price", "latest", "today", "who won", "fixture",
            "fixtures", "when is", "search", "google", "what happened", "current"
        ).any { command.contains(it, ignoreCase = true) }
    }

    private fun selectModelOrder(webSearch: Boolean): List<String> {
        return if (webSearch) {
            listOf("gemini-3.8-flash", "gemini-4-hydrogen", "gemini-3.5-flash-lite")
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
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            return@withContext JarvisActionResponse(
                "NONE", "", "",
                "Your Gemini API key is empty. Paste it in May and tap Save."
            )
        }

        val webSearch = needsWebSearch(userCommand)

        val systemPrompt = """
You are MAY, a fast personal AI assistant on Android.
Return ONLY raw JSON (no markdown fences):
{"action":"NONE|OPEN_APP|CALL|WHATSAPP_SEND|WHATSAPP_REPLY|CLICK_TEXT|CLICK_POS|SCROLL_DOWN|SCROLL_UP|TYPE_TEXT|BACK|HOME|SET_ALARM|PLAY_MEDIA|SAVE_MEMORY|MORNING_BRIEF|SEE_SCREEN","target":"","extra":"","spokenReply":"concise natural answer under 35 words","continueLoop":false,"expectFollowUp":false}

RULES:
- For live scores, Premier League results, news, weather, or current facts, summarize concisely in spokenReply with action="NONE".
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

        var lastErrorSummary = "No internet connection detected."

        // Try with Google Search tool first for web queries, then fallback without tools if needed
        val searchModes = if (webSearch) listOf(true, false) else listOf(false)

        for (useSearchTool in searchModes) {
            for (model in selectModelOrder(webSearch)) {
                try {
                    val bodyJson = JSONObject().apply {
                        put("contents", JSONArray().put(JSONObject().put("parts", userParts)))
                        if (useSearchTool) {
                            put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
                        }
                    }

                    val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$cleanKey")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json")
                        connectTimeout = 10000
                        readTimeout = 20000
                        doOutput = true
                    }
                    conn.outputStream.use { it.write(bodyJson.toString().toByteArray(Charsets.UTF_8)) }

                    val code = conn.responseCode
                    if (code in 200..299) {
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
                    } else {
                        val errBody = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                        val apiMsg = try {
                            JSONObject(errBody).optJSONObject("error")?.optString("message").orEmpty()
                        } catch (_: Exception) {
                            ""
                        }
                        lastErrorSummary = when (code) {
                            400 -> "API request error 400: ${apiMsg.take(80)}"
                            401, 403 -> "Invalid or restricted Gemini API key ($code). Check Google AI Studio."
                            429 -> "Gemini API rate limit reached (429). Wait a moment and retry."
                            else -> "Gemini server error ($code):${apiMsg.take(60)}"
                        }
                    }
                } catch (e: Exception) {
                    lastErrorSummary = "Network error: ${e.javaClass.simpleName} -${e.message?.take(60)}"
                }
            }
        }

        JarvisActionResponse("NONE", "", "", lastErrorSummary)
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
        val plainReply = cleaned.replace("\n", " ").take(240).ifBlank { "Done." }
        return JarvisActionResponse("NONE", "", "", plainReply)
    }
}
