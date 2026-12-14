package com.kyeyune.jarvis

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class MayCommandResponse(
    val action: String,
    val target: String = "",
    val text: String = "",
    val reply: String = "Done.",
    val continueLoop: Boolean = false,
    val expectFollowUp: Boolean = false
)

class GeminiClient(rawApiKey: String) {

    private val apiKey = rawApiKey.trim()
    private val models = listOf("gemini-3.8-flash", "gemini-3.5-flash-lite")
    private var lastApiError = ""

    suspend fun processCommand(
        userCommand: String,
        screenContext: String,
        whatsappContext: String,
        savedMemories: String,
        screenshotBase64: String? = null,
        stepNumber: Int = 1
    ): MayCommandResponse = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext MayCommandResponse(
                action = "SPEAK",
                reply = "Your Gemini API key is empty. Open May and save your API key first."
            )
        }

        val systemInstruction = """
            You are MAY, a fast, precise Android device-controlling assistant for Paul in Kampala, Uganda.
            Return ONLY a valid JSON object with keys: "action", "target", "text", "reply", "continueLoop", "expectFollowUp".
            
            Available actions:
            - "OPEN_APP": Open an app by name in `target` (e.g., "WhatsApp", "WhatsApp Business", "YouTube", "Google Chat", "Keep Notes", "Spotify", "Chrome").
            - "CLICK_TEXT": Tap an on-screen button, contact, or item matching `target` from Screen Context.
            - "TYPE_TEXT": Type `text` into the focused input field (or field matching `target`).
            - "SCROLL": Scroll the current screen (`target` = "DOWN" or "UP").
            - "BACK": Press Android Back.
            - "HOME": Go to Android Home screen.
            - "SAVE_MEMORY": Save an important fact, number, or note in `text` and confirm in `reply`.
            - "WEB_SEARCH": Use ONLY when the user asks for live internet facts, football/Premier League scores, F1 schedules, weather, news, or real-time info not on screen. Put the clear search query in `target`.
            - "SEE_SCREEN": Use ONLY if Screen Context is empty/unclear and you need a screenshot (`stepNumber` == 1).
            - "SPEAK": Answer directly using Screen Context, Saved Memories, or Notifications without changing the screen.
            
            Rules:
            1. Keep `reply` concise (1-2 short spoken sentences).
            2. Set `continueLoop` = true ONLY when a multi-step UI flow requires another action after this one.
        """.trimIndent()

        val userPrompt = buildString {
            append("User Command: $userCommand\n")
            append("Step: $stepNumber\n")
            if (savedMemories.isNotBlank()) append("\nSaved Memories:\n$savedMemories\n")
            if (whatsappContext.isNotBlank()) append("\nRecent Notifications & Inbox:\n$whatsappContext\n")
            if (screenContext.isNotBlank()) append("\nCurrent Screen UI Elements:\n$screenContext\n")
        }

        val partsArray = JSONArray().apply {
            put(JSONObject().put("text", userPrompt))
            if (!screenshotBase64.isNullOrBlank()) {
                put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", screenshotBase64)
                    )
                )
            }
        }

        val requestBody = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", partsArray)))
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.1)
                    .put("responseMimeType", "application/json")
            )

        val rawJson = callGeminiEndpoint(requestBody)
            ?: return@withContext MayCommandResponse(
                action = "SPEAK",
                reply = "Gemini API error: ${lastApiError.ifBlank { "No response from server. Check data or proxy." }}"
            )

        val parsed = parseCommandJson(rawJson)

        if (parsed.action.equals("WEB_SEARCH", ignoreCase = true)) {
            val searchQuery = parsed.target.ifBlank { userCommand }
            val groundedAnswer = performGroundedWebSearch(searchQuery)
            return@withContext MayCommandResponse(
                action = "SPEAK",
                reply = groundedAnswer,
                continueLoop = false,
                expectFollowUp = parsed.expectFollowUp
            )
        }

        return@withContext parsed
    }

    private fun performGroundedWebSearch(query: String): String {
        val searchBody = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put(
                            "text",
                            "You are MAY, a helpful voice assistant in Kampala, Uganda (EAT timezone). " +
                                "Use Google Search to give an accurate, up-to-date answer in 2 concise spoken sentences. Do not use markdown or bullet points."
                        )
                    )
                )
            )
            .put(
                "contents",
                JSONArray().put(
                    JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", query)))
                )
            )
            .put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
            .put("generationConfig", JSONObject().put("temperature", 0.2))

        val result = callGeminiEndpoint(searchBody)
        return if (!result.isNullOrBlank()) {
            result.replace("*", "").replace("#", "").trim()
        } else {
            "Web search failed: ${lastApiError.ifBlank { "Unable to reach Google Search." }}"
        }
    }

    private fun callGeminiEndpoint(payload: JSONObject): String? {
        for (model in models) {
            try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    connectTimeout = 15000
                    readTimeout = 25000
                    doOutput = true
                }

                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(payload.toString())
                    writer.flush()
                }

                val code = conn.responseCode
                if (code in 200..299) {
                    val responseStr = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                    val root = JSONObject(responseStr)
                    val candidates = root.optJSONArray("candidates") ?: continue
                    if (candidates.length() == 0) continue
                    val parts = candidates.getJSONObject(0)
                        .optJSONObject("content")
                        ?.optJSONArray("parts") ?: continue

                    val combinedText = buildString {
                        for (i in 0 until parts.length()) {
                            val t = parts.getJSONObject(i).optString("text", "")
                            if (t.isNotBlank()) append(t)
                        }
                    }
                    if (combinedText.isNotBlank()) {
                        lastApiError = ""
                        return combinedText.trim()
                    }
                } else {
                    val errBody = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    val apiMsg = try {
                        JSONObject(errBody).optJSONObject("error")?.optString("message", "")
                    } catch (_: Exception) {
                        ""
                    }
                    lastApiError = if (!apiMsg.isNullOrBlank()) {
                        "HTTP $code -$apiMsg"
                    } else {
                        "HTTP $code on$model"
                    }
                }
            } catch (e: Exception) {
                lastApiError = "${e.javaClass.simpleName}:${e.message ?: "network failure"}"
            }
        }
        return null
    }

    private fun parseCommandJson(raw: String): MayCommandResponse {
        return try {
            val cleaned = raw
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            val obj = JSONObject(cleaned)
            MayCommandResponse(
                action = obj.optString("action", "SPEAK").uppercase(),
                target = obj.optString("target", ""),
                text = obj.optString("text", ""),
                reply = obj.optString("reply", "Done."),
                continueLoop = obj.optBoolean("continueLoop", false),
                expectFollowUp = obj.optBoolean("expectFollowUp", false)
            )
        } catch (_: Exception) {
            MayCommandResponse(action = "SPEAK", reply = raw.take(220))
        }
    }
}
