package com.kyeyune.jarvis

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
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
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    // Live session state machine
    private enum class VoiceState { IDLE, PASSIVE_WAKE, LIVE_LISTENING, PROCESSING, SPEAKING }
    private var state = VoiceState.IDLE
    private var liveSessionTurnsLeft = 0
    private var beepMuted = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val wakeRegex = Regex(
        """\b(hey\s+may|hey\s+mae|hey\s+me|hey\s+mate|hey\s+my|a\s+may|okay\s+may|ok\s+may)\b""",
        RegexOption.IGNORE_CASE
    )
    private val endSessionRegex = Regex(
        """\b(stop listening|that's all|thats all|go to sleep|never mind|cancel|goodbye|bye may)\b""",
        RegexOption.IGNORE_CASE
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        executor = CommandExecutor(this)
        memory = MayMemoryStore(this)
        tts = TextToSpeech(this, this)
        startForegroundNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "ACTION_STOP_ALL") {
            isWakeActive = false
            transitionTo(VoiceState.IDLE)
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.hasExtra("WAKE_MODE") == true) {
            isWakeActive = intent.getBooleanExtra("WAKE_MODE", false)
            if (isWakeActive) {
                transitionTo(VoiceState.PASSIVE_WAKE)
            } else {
                transitionTo(VoiceState.IDLE)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    private fun transitionTo(newState: VoiceState) {
        mainHandler.post {
            mainHandler.removeCallbacksAndMessages(null)
            state = newState

            when (newState) {
                VoiceState.IDLE -> {
                    destroyRecognizer()
                    tts?.stop()
                    setRecognizerBeepMuted(false)
                    abandonLiveAudioFocus()
                }
                VoiceState.PASSIVE_WAKE -> {
                    if (!isWakeActive) return@post
                    liveSessionTurnsLeft = 0
                    abandonLiveAudioFocus()
                    setRecognizerBeepMuted(true)
                    startRecognizer(isPassiveWake = true)
                }
                VoiceState.LIVE_LISTENING -> {
                    requestLiveAudioFocus()
                    setRecognizerBeepMuted(true)
                    startRecognizer(isPassiveWake = false)
                }
                VoiceState.PROCESSING -> {
                    destroyRecognizer()
                    setRecognizerBeepMuted(false)
                }
                VoiceState.SPEAKING -> {
                    destroyRecognizer()
                    setRecognizerBeepMuted(false)
                }
            }
        }
    }

    private fun setRecognizerBeepMuted(mute: Boolean) {
        if (mute == beepMuted) return
        try {
            val direction = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
            audioManager.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, direction, 0)
            audioManager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, direction, 0)
            beepMuted = mute
        } catch (_: Exception) {
            // Ignore DND restrictions on devices with strict policy
        }
    }

    private fun requestLiveAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest == null) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(attrs)
                    .build()
            }
            focusRequest?.let { audioManager.requestAudioFocus(it) }
        }
    }

    private fun abandonLiveAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        }
    }

    private fun destroyRecognizer() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
    }

    private fun startRecognizer(isPassiveWake: Boolean) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        destroyRecognizer()

        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    if (state == VoiceState.PASSIVE_WAKE && isWakeActive) {
                        mainHandler.postDelayed({
                            if (state == VoiceState.PASSIVE_WAKE) startRecognizer(true)
                        }, 350L)
                    } else if (state == VoiceState.LIVE_LISTENING) {
                        // Silence timeout in Live mode -> smoothly drop back to passive wake
                        if (isWakeActive) transitionTo(VoiceState.PASSIVE_WAKE)
                        else transitionTo(VoiceState.IDLE)
                    }
                }

                override fun onResults(results: Bundle?) {
                    val hypotheses = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.filter { it.isNotBlank() }
                        ?.take(3)
                        .orEmpty()

                    if (hypotheses.isEmpty()) {
                        onError(SpeechRecognizer.ERROR_NO_MATCH)
                        return
                    }

                    if (isPassiveWake) {
                        val matched = hypotheses.firstOrNull { wakeRegex.containsMatchIn(it) }
                        if (matched != null) {
                            val strippedList = hypotheses.map {
                                it.replace(wakeRegex, "").trim()
                            }.filter { it.isNotBlank() }

                            liveSessionTurnsLeft = 3
                            if (strippedList.isNotEmpty()) {
                                val combined = formatHypotheses(strippedList)
                                handleLiveCommand(combined)
                            } else {
                                // User said just "Hey May" -> greet cleanly and enter Live listening
                                speakAndContinue("Yes?", keepLiveOpen = true)
                            }
                        } else if (state == VoiceState.PASSIVE_WAKE && isWakeActive) {
                            mainHandler.postDelayed({
                                if (state == VoiceState.PASSIVE_WAKE) startRecognizer(true)
                            }, 200L)
                        }
                    } else {
                        val primary = hypotheses[0]
                        if (endSessionRegex.containsMatchIn(primary)) {
                            liveSessionTurnsLeft = 0
                            speakAndContinue("Okay.", keepLiveOpen = false)
                            return
                        }
                        val combined = formatHypotheses(hypotheses)
                        handleLiveCommand(combined)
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
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (isPassiveWake) 1200L else 2000L
            )
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (isPassiveWake) 1000L else 1600L
            )
        }
        speechRecognizer?.startListening(intent)
    }

    private fun formatHypotheses(list: List<String>): String {
        return if (list.size > 1) {
            "${list[0]} (Alternatives heard: ${list.drop(1).joinToString(" | ")})"
        } else {
            list[0]
        }
    }

    private fun handleLiveCommand(command: String) {
        transitionTo(VoiceState.PROCESSING)
        val primaryCommand = command.substringBefore(" (Alternatives heard:").trim()

        val fastResult = executor.tryLocalFastPath(primaryCommand)
        if (fastResult != null) {
            liveSessionTurnsLeft = (liveSessionTurnsLeft - 1).coerceAtLeast(0)
            speakAndContinue(fastResult, keepLiveOpen = liveSessionTurnsLeft > 0)
            return
        }

        val prefs = getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("gemini_api_key", "").orEmpty()
        val gmailBridgeUrl = prefs.getString("gmail_bridge_url", "").orEmpty()
        val gemini = GeminiClient(apiKey)

        serviceScope.launch {
            var screenshotB64: String? = null
            var finalReply = "Done."
            var modelWantsFollowUp = false

            val gmailSummary = if (
                gmailBridgeUrl.isNotBlank() &&
                (primaryCommand.contains("email", true) || primaryCommand.contains("gmail", true) ||
                 primaryCommand.contains("inbox", true) || primaryCommand.contains("mail", true))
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
                modelWantsFollowUp = response.expectFollowUp

                if (!response.continueLoop) break
                delay(1000L)
            }

            liveSessionTurnsLeft = if (modelWantsFollowUp) {
                2
            } else {
                (liveSessionTurnsLeft - 1).coerceAtLeast(0)
            }
            speakAndContinue(finalReply, keepLiveOpen = liveSessionTurnsLeft > 0)
        }
    }

    private fun speakAndContinue(text: String, keepLiveOpen: Boolean) {
        transitionTo(VoiceState.SPEAKING)
        if (ttsReady && text.isNotBlank()) {
            val utteranceId = if (keepLiveOpen) "may_live_turn" else "may_end_turn"
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        } else {
            onUtteranceFinished(keepLiveOpen)
        }
    }

    private fun onUtteranceFinished(keepLiveOpen: Boolean) {
        if (!isWakeActive) {
            transitionTo(VoiceState.IDLE)
            return
        }
        if (keepLiveOpen) {
            // Stay in Gemini Live conversation mode without requiring "Hey May" again
            mainHandler.postDelayed({ transitionTo(VoiceState.LIVE_LISTENING) }, 250L)
        } else {
            mainHandler.postDelayed({ transitionTo(VoiceState.PASSIVE_WAKE) }, 300L)
        }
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
            .setContentTitle("May Live Voice Active")
            .setContentText("Say 'Hey May' anytime hands-free")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop May", stopPending)
            .build()
        startForeground(101, notif)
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
            tts?.setSpeechRate(1.06f)

            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    mainHandler.post { onUtteranceFinished(utteranceId == "may_live_turn") }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    mainHandler.post { onUtteranceFinished(false) }
                }
            })
            ttsReady = true
        }
    }

    override fun onDestroy() {
        isRunning = false
        isWakeActive = false
        transitionTo(VoiceState.IDLE)
        tts?.shutdown()
        serviceScope.cancel()
        super.onDestroy()
    }
}
