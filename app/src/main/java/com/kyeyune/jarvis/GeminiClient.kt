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

    private val fallbackModels = listOf(
        "gemini-3.8-flash",
        "gemini-3.5-flash-lite"
    )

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
You are MAY, a fast, sharp personal AI assistant running on Android.
Respond ONLY with valid JSON matching this schema:
{
  "action": "NONE | OPEN_APP | CALL | WHATSAPP_SEND | WHATSAPP_REPLY | CLICK_TEXT | CLICK_POS | SCROLL_DOWN | SCROLL_UP | TYPE_TEXT | BACK | HOME | SET_ALARM | PLAY_MEDIA | SAVE_MEMORY | MORNING_BRIEF | SEE_SCREEN",
  "target": "string",
  "extra": "string",
  "spokenReply": "concise natural spoken response under 30 words",
  "continueLoop": false,
  "expectFollowUp": false
}

STRICT BACKGROUND READING & VOICE RULES:
- NEVER use OPEN_APP when the user asks to read, check, summarize, search, or update them on emails, Gmail, WhatsApp, messages, or any app notifications. Answer directly from Background App Notifications & Live Gmail Inbox using action="NONE".
- ONLY use OPEN_APP when the user explicitly commands "open [app name]" or "launch [app name]".
- The User Command may include "(Alternatives heard: ...)". Speech-to-text often mishears Ugandan names, places, or app names (e.g., "Cambodia" for "Kyambogo", "Boda work" for "Bodawerk", "supper" for "Sapa"). Always infer the intended word from context, contacts, and saved memories.
- If the user says "when I say [X] I mean [Y]" or "remember [fact]", use action="SAVE_MEMORY" with target="[fact or pronunciation rule]" so you remember it permanently.
- If the user says "reply to [name] saying [msg]", use WHATSAPP_REPLY with target="[name]" and extra="[msg]".
- If the user asks "what am I looking at?" or "read my screen", and no screenshot is attached yet, set action="SEE_SCREEN" and continueLoop=true.
- If you ask the user a follow-up question in spokenReply, set expectFollowUp=true.

Saved User Memories & Pronunciation Corrections:
$savedMemories

Background App Notifications & Live Gmail Inbox:
$whatsappContext

Current Visible Screen Text (step $stepNumber):
${screenContext.take(2500)}
        """.trimIndent()

        val userParts = JSONArray().apply {
            put(JSONObject().put("text", "System Instructions:\n$systemPrompt\n\nUser Command: $userCommand"))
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

        val bodyJson = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", userParts)))
            put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        }

        for (model in fallbackModels) {
            try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 12000
                    readTimeout = 20000
                    doOutput = true
                }
                conn.outputStream.use { it.write(bodyJson.toString().toByteArray()) }

                if (conn.responseCode in 200..299) {
                    val raw = conn.inputStream.bufferedReader().readText()
                    val text = JSONObject(raw)
                        .getJSONArray("candidates")
                        .getJSONObject(0)
                        .getJSONObject("content")
                        .getJSONArray("parts")
                        .getJSONObject(0)
                        .getString("text")

                    val parsed = JSONObject(text)
                    return@withContext JarvisActionResponse(
                        action = parsed.optString("action", "NONE"),
                        target = parsed.optString("target", ""),
                        extra = parsed.optString("extra", ""),
                        spokenReply = parsed.optString("spokenReply", "Done."),
                        continueLoop = parsed.optBoolean("continueLoop", false),
                        expectFollowUp = parsed.optBoolean("expectFollowUp", false)
                    )
                }
            } catch (_: Exception) {
            }
        }

        JarvisActionResponse("NONE", "", "", "I could not reach Gemini right now. Check your internet connection.")
    }
}
