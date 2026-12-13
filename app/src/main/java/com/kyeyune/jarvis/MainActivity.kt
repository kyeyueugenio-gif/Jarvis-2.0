package com.kyeyune.jarvis

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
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
            launchVoiceRecognizer()
        }
    }

    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull().orEmpty()
            if (spoken.isNotBlank()) {
                binding.etCommand.setText(spoken)
                runMayCommand(spoken)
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

        binding.etApiKey.setText(prefs.getString("gemini_api_key", ""))

        binding.btnSaveKey.setOnClickListener {
            val key = binding.etApiKey.text.toString().trim()
            prefs.edit().putString("gemini_api_key", key).apply()
            Toast.makeText(this, "API key saved for May", Toast.LENGTH_SHORT).show()
        }

        binding.btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnNotifAccess.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        binding.btnOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                startHudService(wakeMode = wakeEnabled)
                Toast.makeText(this, "May HUD active", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnWakeToggle.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Enable May HUD overlay first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                ensureAllPermissions()
                return@setOnClickListener
            }
            wakeEnabled = !wakeEnabled
            binding.btnWakeToggle.text = if (wakeEnabled) "Hey May: ON" else "Hey May: OFF"
            startHudService(wakeMode = wakeEnabled)
            updateStatusBanner()
        }

        binding.btnSend.setOnClickListener {
            val cmd = binding.etCommand.text.toString().trim()
            if (cmd.isNotBlank()) runMayCommand(cmd)
        }

        binding.btnVoice.setOnClickListener {
            ensureAllPermissions()
        }
    }

    private fun startHudService(wakeMode: Boolean) {
        val intent = Intent(this, FloatingOverlayService::class.java).apply {
            putExtra("WAKE_MODE", wakeMode)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        updateStatusBanner()
    }

    private fun updateStatusBanner() {
        val a11y = AssistantAccessibilityService.instance != null
        val hud = Settings.canDrawOverlays(this)
        val wa = JarvisNotificationService.instance != null
        binding.tvStatus.text =
            "A11y: ${if (a11y) "ON" else "OFF"} | HUD: ${if (hud) "ON" else "OFF"} | WhatsApp: ${if (wa) "ON" else "OFF"} | Wake: ${if (wakeEnabled) "ON" else "OFF"}"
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
        } else {
            launchVoiceRecognizer()
        }
    }

    private fun launchVoiceRecognizer() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PROMPT, "May is listening...")
        }
        try {
            speechLauncher.launch(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Speech recognizer unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    private fun runMayCommand(command: String) {
        appendLog("You: $command")
        binding.etCommand.text.clear()

        val fastResult = executor.tryLocalFastPath(command)
        if (fastResult != null) {
            appendLog("May [FAST]: $fastResult")
            speak(fastResult)
            return
        }

        val apiKey = prefs.getString("gemini_api_key", "").orEmpty()
        val gemini = GeminiClient(apiKey)

        lifecycleScope.launch {
            var screenshotB64: String? = null
            var outcome = "Done."

            for (step in 1..3) {
                val screenText = AssistantAccessibilityService.instance?.dumpVisibleText() ?: ""
                val whatsappText = JarvisNotificationService.getLatestSummary()
                val memories = memory.getAllFacts()

                val response = gemini.processCommand(
                    userCommand = command,
                    screenContext = screenText,
                    whatsappContext = whatsappText,
                    savedMemories = memories,
                    screenshotBase64 = screenshotB64,
                    stepNumber = step
                )

                if (response.action.equals("SEE_SCREEN", ignoreCase = true)) {
                    screenshotB64 = AssistantAccessibilityService.instance?.captureScreenBase64()
                    if (screenshotB64 == null) {
                        outcome = "Enable Accessibility Service on Android 11+ to use Screen Vision."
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
            tts?.language = Locale.US
            ttsReady = true
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
