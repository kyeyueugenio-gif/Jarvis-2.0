package com.kyeyune.jarvis

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

class FloatingOverlayService : Service(), TextToSpeech.OnInitListener {

    companion object {
        var isRunning = false
            private set
        var isWakeActive = false
            private set
    }

    private lateinit var executor: CommandExecutor
    private lateinit var memory: MayMemoryStore
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var activeCommandListening = false
    private var isProcessingOrSpeaking = false
    private var pendingFollowUp = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        executor = CommandExecutor(this)
        memory = MayMemoryStore(this)
        tts = TextToSpeech(this, this)
        startForegroundNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "ACTION_STOP_ALL") {
            isWakeActive = false
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.hasExtra("WAKE_MODE") == true) {
            isWakeActive = intent.getBooleanExtra("WAKE_MODE", false)
            if (isWakeActive) {
                startPassiveWakeLoop()
            } else {
                mainHandler.removeCallbacksAndMessages(null)
                speechRecognizer?.cancel()
                stopSelf()
                return START_NOT_STICKY
            }
        }

        return START_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "may_voice_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "Hey May Voice Service", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }

        val stopIntent = Intent(this, FloatingOverlayService::class.java).apply {
            action = "ACTION_STOP_ALL"
        }
        val stopPending = PendingIntent.getService(
            this, 0, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Hey May Active")
            .setContentText("Listening hands-free in background (No HUD)")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop May", stopPending)
            .build()
        startForeground(101, notif)
    }

    private fun startPassiveWakeLoop() {
        if (!isWakeActive || activeCommandListening || isProcessingOrSpeaking) return
        startRecognizer(isWakePass = true)
    }

    private fun listenForActiveCommand() {
        mainHandler.removeCallbacksAndMessages(null)
        activeCommandListening = true
        startRecognizer(isWakePass = false)
    }

    private fun startRecognizer(isWakePass: Boolean) {
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) return@post
            try {
                speechRecognizer?.destroy()
            } catch (_: Exception) {}

            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}

                    override fun onError(error: Int) {
                        activeCommandListening = false
                        if (isWakeActive && !isProcessingOrSpeaking) {
                            mainHandler.postDelayed({ startPassiveWakeLoop() }, 400L)
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        val hypotheses = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.filter { it.isNotBlank() }
                            ?.take(3)
                            .orEmpty()

                        if (hypotheses.isEmpty()) {
                            activeCommandListening = false
                            if (isWakeActive && !isProcessingOrSpeaking) {
                                mainHandler.postDelayed({ startPassiveWakeLoop() }, 250L)
                            }
                            return
                        }

                        val wakeRegex = Regex(
                            """\b(hey\s+may|hey\s+mae|hey\s+me|hey\s+mate|hey\s+my|a\s+may|may)\b""",
                            RegexOption.IGNORE_CASE
                        )

                        if (isWakePass) {
                            val matchedLine = hypotheses.firstOrNull { wakeRegex.containsMatchIn(it) }
                            if (matchedLine != null) {
                                val cleanedHypotheses = hypotheses.map { line ->
                                    line.replace(wakeRegex, "").trim()
                                }.filter { it.isNotBlank() }

                                if (cleanedHypotheses.isNotEmpty()) {
                                    activeCommandListening = false
                                    val combinedCommand = if (cleanedHypotheses.size > 1) {
                                        "${cleanedHypotheses[0]} (Alternatives heard: ${cleanedHypotheses.drop(1).joinToString(" | ")})"
                                    } else {
                                        cleanedHypotheses[0]
                                    }
                                    handleMayCommand(combinedCommand)
                                } else {
                                    isProcessingOrSpeaking = true
                                    pendingFollowUp = true
                                    speak("Yes?")
                                }
                            } else if (isWakeActive && !isProcessingOrSpeaking) {
                                mainHandler.postDelayed({ startPassiveWakeLoop() }, 250L)
                            }
                        } else {
                            activeCommandListening = false
                            val combinedCommand = if (hypotheses.size > 1) {
                                "${hypotheses[0]} (Alternatives heard: ${hypotheses.drop(1).joinToString(" | ")})"
                            } else {
                                hypotheses[0]
                            }
                            handleMayCommand(combinedCommand)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-UG")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-UG")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            }
            speechRecognizer?.startListening(intent)
        }
    }

    private fun handleMayCommand(command: String) {
        isProcessingOrSpeaking = true
        val primaryCommand = command.substringBefore(" (Alternatives heard:").trim()
        val fastResult = executor.tryLocalFastPath(primaryCommand)
        if (fastResult != null) {
            speak(fastResult)
            return
        }

        val prefs = getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("gemini_api_key", "").orEmpty()
        val gmailBridgeUrl = prefs.getString("gmail_bridge_url", "").orEmpty()
        val gemini = GeminiClient(apiKey)

        serviceScope.launch {
            var screenshotB64: String? = null
            var finalReply = "Done."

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
                        finalReply = "Enable Accessibility Service so I can see your screen."
                        break
                    }
                    continue
                }

                finalReply = executor.execute(response)
                pendingFollowUp = response.expectFollowUp

                if (!response.continueLoop) break
                delay(1200L)
            }

            speak(finalReply)
        }
    }

    private fun speak(text: String) {
        if (ttsReady && text.isNotBlank()) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "may_utterance")
        } else {
            finishSpeakingCycle()
        }
    }

    private fun finishSpeakingCycle() {
        isProcessingOrSpeaking = false
        if (pendingFollowUp) {
            pendingFollowUp = false
            listenForActiveCommand()
        } else if (isWakeActive) {
            mainHandler.postDelayed({ startPassiveWakeLoop() }, 300L)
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

            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    mainHandler.post { finishSpeakingCycle() }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    mainHandler.post { finishSpeakingCycle() }
                }
            })
            ttsReady = true
        }
    }

    override fun onDestroy() {
        isRunning = false
        isWakeActive = false
        mainHandler.removeCallbacksAndMessages(null)
        speechRecognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        serviceScope.cancel()
        super.onDestroy()
    }
}
