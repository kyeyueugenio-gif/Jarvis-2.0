package com.kyeyune.jarvis

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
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
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

class FloatingOverlayService : Service(), TextToSpeech.OnInitListener {

    companion object {
        var isRunning = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private lateinit var executor: CommandExecutor
    private lateinit var memory: MayMemoryStore
    private var hudContainer: LinearLayout? = null
    private var orbView: TextView? = null
    private var captionView: TextView? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var wakeModeActive = false
    private var activeCommandListening = false
    private var pendingFollowUp = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        executor = CommandExecutor(this)
        memory = MayMemoryStore(this)
        tts = TextToSpeech(this, this)
        startForegroundNotification()
        buildHudOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.hasExtra("WAKE_MODE") == true) {
            wakeModeActive = intent.getBooleanExtra("WAKE_MODE", false)
            if (wakeModeActive) {
                showHudStatus("#0284C7", "#38BDF8", "MAY", "Listening for 'Hey May'...")
                startPassiveWakeLoop()
            } else {
                speechRecognizer?.cancel()
                showHudStatus("#0284C7", "#38BDF8", "MAY", null)
            }
        }
        return START_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "may_hud_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "May Assistant HUD", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
        val notif = NotificationCompat.Builder(this, channelId)
            .setContentTitle("May AI Assistant Active")
            .setContentText("Tap HUD or say 'Hey May'")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()
        startForeground(101, notif)
    }

    private fun buildHudOverlay() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val orb = TextView(this).apply {
            text = "MAY"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = makePill("#0284C7", "#38BDF8")
            setPadding(28, 22, 28, 22)
        }

        val caption = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#F8FAFC"))
            background = makePill("#0F172A", "#38BDF8")
            setPadding(24, 14, 24, 14)
            visibility = TextView.GONE
            maxWidth = 620
        }

        val captionParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = 12 }

        container.addView(orb)
        container.addView(caption, captionParams)

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 30
            y = 260
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        orb.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(container, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (abs(event.rawX - initialTouchX) < 15 && abs(event.rawY - initialTouchY) < 15) {
                        listenForActiveCommand()
                    }
                    true
                }
                else -> false
            }
        }

        hudContainer = container
        orbView = orb
        captionView = caption
        windowManager.addView(container, params)
    }

    private fun startPassiveWakeLoop() {
        if (!wakeModeActive || activeCommandListening) return
        startRecognizer(isWakePass = true)
    }

    private fun listenForActiveCommand() {
        activeCommandListening = true
        showHudStatus("#16A34A", "#4ADE80", "LIVE", "Listening...")
        startRecognizer(isWakePass = false)
    }

    private fun startRecognizer(isWakePass: Boolean) {
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) return@post
            speechRecognizer?.destroy()
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {
                        if (!isWakePass && rmsdB > 5f) {
                            orbView?.scaleX = 1.08f
                            orbView?.scaleY = 1.08f
                        } else {
                            orbView?.scaleX = 1.0f
                            orbView?.scaleY = 1.0f
                        }
                    }
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        if (!isWakePass) showHudStatus("#D97706", "#FBBF24", "MAY", "Thinking...")
                    }
                    override fun onError(error: Int) {
                        activeCommandListening = false
                        showHudStatus("#0284C7", "#38BDF8", "MAY", null)
                        if (wakeModeActive) mainHandler.postDelayed({ startPassiveWakeLoop() }, 600L)
                    }
                    override fun onResults(results: Bundle?) {
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty()
                        if (isWakePass) {
                            val lower = spoken.lowercase()
                            if (lower.contains("hey may") || lower.startsWith("may ") || lower == "may") {
                                val stripped = lower.replace("hey may", "").removePrefix("may").trim()
                                if (stripped.isNotBlank()) {
                                    activeCommandListening = false
                                    handleMayCommand(stripped)
                                } else {
                                    speak("Yes?")
                                    listenForActiveCommand()
                                }
                            } else if (wakeModeActive) {
                                mainHandler.postDelayed({ startPassiveWakeLoop() }, 300L)
                            }
                        } else {
                            activeCommandListening = false
                            if (spoken.isNotBlank()) {
                                handleMayCommand(spoken)
                            } else {
                                showHudStatus("#0284C7", "#38BDF8", "MAY", null)
                                if (wakeModeActive) startPassiveWakeLoop()
                            }
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        if (!isWakePass) {
                            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                            if (!partial.isNullOrBlank()) showHudStatus("#16A34A", "#4ADE80", "LIVE", partial)
                        }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, !isWakePass)
            }
            speechRecognizer?.startListening(intent)
        }
    }

    private fun handleMayCommand(command: String) {
        val fastResult = executor.tryLocalFastPath(command)
        if (fastResult != null) {
            showHudStatus("#0284C7", "#38BDF8", "MAY", fastResult, autoHideMs = 3500L)
            speak(fastResult)
            return
        }

        val prefs = getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("gemini_api_key", "").orEmpty()
        val gemini = GeminiClient(apiKey)

        serviceScope.launch {
            var screenshotB64: String? = null
            var finalReply = "Done."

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
                    showHudStatus("#0EA5E9", "#38BDF8", "EYE", "Scanning screen...")
                    screenshotB64 = AssistantAccessibilityService.instance?.captureScreenBase64()
                    if (screenshotB64 == null) {
                        finalReply = "Enable Accessibility Service on Android 11+ so I can see your screen."
                        break
                    }
                    continue
                }

                finalReply = executor.execute(response)
                pendingFollowUp = response.expectFollowUp

                if (!response.continueLoop) break
                delay(1200L)
            }

            showHudStatus("#0284C7", "#38BDF8", "MAY", finalReply, autoHideMs = 4500L)
            speak(finalReply)
        }
    }

    private fun showHudStatus(fillHex: String, strokeHex: String, badge: String, caption: String?, autoHideMs: Long = 0L) {
        mainHandler.post {
            orbView?.text = badge
            orbView?.background = makePill(fillHex, strokeHex)
            if (caption.isNullOrBlank()) {
                captionView?.visibility = TextView.GONE
            } else {
                captionView?.text = caption
                captionView?.visibility = TextView.VISIBLE
                if (autoHideMs > 0L) {
                    mainHandler.postDelayed({ captionView?.visibility = TextView.GONE }, autoHideMs)
                }
            }
        }
    }

    private fun makePill(fillHex: String, strokeHex: String) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 50f
        setColor(Color.parseColor(fillHex))
        setStroke(3, Color.parseColor(strokeHex))
    }

    private fun speak(text: String) {
        if (ttsReady && text.isNotBlank()) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "may_utterance")
        } else if (pendingFollowUp) {
            pendingFollowUp = false
            listenForActiveCommand()
        } else if (wakeModeActive) {
            startPassiveWakeLoop()
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.US
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    mainHandler.post {
                        if (pendingFollowUp) {
                            pendingFollowUp = false
                            listenForActiveCommand()
                        } else if (wakeModeActive) {
                            startPassiveWakeLoop()
                        }
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {}
            })
            ttsReady = true
        }
    }

    override fun onDestroy() {
        isRunning = false
        wakeModeActive = false
        speechRecognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        serviceScope.cancel()
        hudContainer?.let { windowManager.removeView(it) }
        super.onDestroy()
    }
}
