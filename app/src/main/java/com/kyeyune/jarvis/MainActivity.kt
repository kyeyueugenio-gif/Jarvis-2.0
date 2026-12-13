package com.kyeyune.jarvis

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.kyeyune.jarvis.databinding.ActivityMainBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var executor: CommandExecutor
    private lateinit var memory: MayMemoryStore
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var wakeEnabled = false

    private val prefs by lazy {
        getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.RECORD_AUDIO] == true) {
            Toast.makeText(this, "Microphone granted. Tap Hey May toggle now.", Toast.LENGTH_SHORT).show()
        }
    }

    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.filter { it.isNotBlank() }
                ?.take(3)
                .orEmpty()
            if (matches.isNotEmpty()) {
                val combined = if (matches.size > 1) {
                    "${matches[0]} (Alternatives heard: ${matches.drop(1).joinToString(" | ")})"
                } else {
                    matches[0]
                }
                binding.etCommand.setText(matches[0])
                runMayCommand(combined)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        executor = CommandExecutor(this)
        memory = MayMemoryStore(this)
        tts = TextToSpeech(this, this)

        wakeEnabled = FloatingOverlayService.isWakeActive

        binding.etApiKey.setText(prefs.getString("gemini_api_key", ""))
        binding.etGmailBridgeUrl.setText(prefs.getString("gmail_bridge_url", ""))

        binding.btnSaveKey.setOnClickListener {
            val key = binding.etApiKey.text.toString().trim()
            val bridgeUrl = binding.etGmailBridgeUrl.text.toString().trim()
            prefs.edit()
                .putString("gemini_api_key", key)
                .putString("gmail_bridge_url", bridgeUrl)
                .apply()
            Toast.makeText(this, "Saved config for May", Toast.LENGTH_SHORT).show()
        }

        binding.btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnNotifAccess.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        binding.btnWakeToggle.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                ensureAllPermissions()
                return@setOnClickListener
            }
            wakeEnabled = !wakeEnabled
            syncBackgroundService()
            updateStatusBanner()
            Toast.makeText(
                this,
                if (wakeEnabled) "Listening for 'Hey May' in background (No HUD)" else "Hey May wake mode OFF",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnSend.setOnClickListener {
            val cmd = binding.etCommand.text.toString().trim()
            if (cmd.isNotBlank()) runMayCommand(cmd)
        }

        binding.btnVoice.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                ensureAllPermissions()
            } else {
                launchVoiceRecognizer()
            }
        }
    }

    private fun syncBackgroundService() {
        val intent = Intent(this, FloatingOverlayService::class.java).apply {
            putExtra("WAKE_MODE", wakeEnabled)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        wakeEnabled = FloatingOverlayService.isWakeActive
        updateStatusBanner()
    }

    private fun updateStatusBanner() {
        val a11y = AssistantAccessibilityService.instance != null
        val listenerOn = JarvisNotificationService.instance != null
        binding.btnWakeToggle.text = if (wakeEnabled) "3. Hey May Background Wake: ON" else "3. Hey May Background Wake: OFF"
        binding.tvStatus.text =
            "A11y: ${if (a11y) "ON" else "OFF"} | All-App Listener: ${if (listenerOn) "ON" else "OFF"} | Hey May: ${if (wakeEnabled) "ON" else "OFF"}"
    }

    private fun ensureAllPermissions() {
        val needed = listOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR
        ).filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }

        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun launchVoiceRecognizer() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-UG")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-UG")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "May is listening...")
        }
        try {
            speechLauncher.launch(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Speech recognizer unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    private fun runMayCommand(command: String) {
        val primaryCommand = command.substringBefore(" (Alternatives heard:").trim()
        appendLog("You: $primaryCommand")
        binding.etCommand.text.clear()

        val fastResult = executor.tryLocalFastPath(primaryCommand)
        if (fastResult != null) {
            appendLog("May [FAST]: $fastResult")
            speak(fastResult)
            return
        }

        val apiKey = prefs.getString("gemini_api_key", "").orEmpty()
        val gmailBridgeUrl = prefs.getString("gmail_bridge_url", "").orEmpty()
        val gemini = GeminiClient(apiKey)

        lifecycleScope.launch {
            var screenshotB64: String? = null
            var outcome = "Done."

            val gmailSummary = if (
                gmailBridgeUrl.isNotBlank() &&
                (command.contains("email", true) || command.contains("gmail", true) ||
                 command.contains("inbox", true) || command.contains("mail", true))
            ) {
                executor.fetchGmailBackground(gmailBridgeUrl, primaryCommand)
            } else {
                ""
            }

            for (step in 1..3) {
                val screenText = AssistantAccessibilityService.instance?.dumpVisibleText() ?: ""
                val appUpdates = JarvisNotificationService.getLatestSummary()
                val combinedBackgroundData = buildString {
                    append(appUpdates)
                    if (gmailSummary.isNotBlank()) {
                        append("\n\nLive Gmail Inbox Results:\n")
                        append(gmailSummary)
                    }
                }
                val memories = memory.getAllFacts()

                val response = gemini.processCommand(
                    userCommand = command,
                    screenContext = screenText,
                    whatsappContext = combinedBackgroundData,
                    savedMemories = memories,
                    screenshotBase64 = screenshotB64,
                    stepNumber = step
                )

                if (response.action.equals("SEE_SCREEN", ignoreCase = true)) {
                    screenshotB64 = AssistantAccessibilityService.instance?.captureScreenBase64()
                    if (screenshotB64 == null) {
                        outcome = "Enable Accessibility Service to use Screen Vision."
                        break
                    }
                    continue
                }

                outcome = executor.execute(response)
                appendLog("May [${response.action}]: $outcome")
                if (!response.continueLoop) break
                delay(1200L)
            }
            speak(outcome)
        }
    }

    private fun appendLog(line: String) {
        binding.tvLog.append("\n$line")
    }

    private fun speak(text: String) {
        if (ttsReady && text.isNotBlank()) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "may_utterance")
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("en", "GB")
            val bestVoice = tts?.voices?.firstOrNull { v ->
                v.locale.language == "en" &&
                !v.isNetworkConnectionRequired &&
                (v.name.contains("female", true) || v.name.contains("sfg", true) || v.name.contains("gba", true))
            } ?: tts?.voices?.firstOrNull { v ->
                v.locale.language == "en" && v.quality >= Voice.QUALITY_HIGH
            }
            if (bestVoice != null) {
                tts?.voice = bestVoice
            }
            tts?.setPitch(1.04f)
            tts?.setSpeechRate(1.05f)
            ttsReady = true
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
