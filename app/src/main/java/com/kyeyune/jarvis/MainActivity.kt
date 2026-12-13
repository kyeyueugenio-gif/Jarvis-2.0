package com.kyeyune.jarvis

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var executor: CommandExecutor
    private var tts: TextToSpeech? = null
    private var ttsReady = false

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
                runJarvisCommand(spoken)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        executor = CommandExecutor(this)
        tts = TextToSpeech(this, this)

        binding.etApiKey.setText(prefs.getString("gemini_api_key", ""))

        binding.btnSaveKey.setOnClickListener {
            val key = binding.etApiKey.text.toString().trim()
            prefs.edit().putString("gemini_api_key", key).apply()
            Toast.makeText(this, "API key saved", Toast.LENGTH_SHORT).show()
        }

        binding.btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                startService(Intent(this, FloatingOverlayService::class.java))
                Toast.makeText(this, "Jarvis bubble active", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnSend.setOnClickListener {
            val cmd = binding.etCommand.text.toString().trim()
            if (cmd.isNotBlank()) {
                runJarvisCommand(cmd)
            }
        }

        binding.btnVoice.setOnClickListener {
            ensurePermissionsAndListen()
        }

        if (intent?.getBooleanExtra("AUTO_LISTEN", false) == true) {
            ensurePermissionsAndListen()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("AUTO_LISTEN", false)) {
            ensurePermissionsAndListen()
        }
    }

    override fun onResume() {
        super.onResume()
        val a11yEnabled = AssistantAccessibilityService.instance != null
        val overlayEnabled = Settings.canDrawOverlays(this)
        val notifEnabled = JarvisNotificationService.instance != null
        binding.tvStatus.text =
            "A11y: ${if (a11yEnabled) "ON" else "OFF"} | Bubble: ${if (overlayEnabled) "ON" else "OFF"} | WhatsApp: ${if (notifEnabled) "ON" else "OFF"}"
    }

    private fun ensurePermissionsAndListen() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CALL_PHONE)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.READ_CONTACTS)
        }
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
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Listening...")
        }
        try {
            speechLauncher.launch(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Speech recognizer unavailable on this device", Toast.LENGTH_SHORT).show()
        }
    }

    private fun runJarvisCommand(command: String) {
        appendLog("You: $command")
        binding.etCommand.text.clear()

        val fastResult = executor.tryLocalFastPath(command)
        if (fastResult != null) {
            appendLog("Jarvis [FAST]: $fastResult")
            speak(fastResult)
            return
        }

        val apiKey = prefs.getString("gemini_api_key", "").orEmpty()
        val screenText = AssistantAccessibilityService.instance?.dumpVisibleText() ?: "Accessibility off."
        val whatsappText = JarvisNotificationService.getLatestSummary()

        lifecycleScope.launch {
            val gemini = GeminiClient(apiKey)
            val response = gemini.processCommand(command, screenText, whatsappText)
            val outcome = executor.execute(response)
            appendLog("Jarvis [${response.action}]: $outcome")
            speak(outcome)
        }
    }

    private fun appendLog(line: String) {
        binding.tvLog.append("\n$line")
    }

    private fun speak(text: String) {
        if (ttsReady && text.isNotBlank()) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_utterance")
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
