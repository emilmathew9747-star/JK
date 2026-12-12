package com.jarvis.assistant.service

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.R
import com.jarvis.assistant.command.CommandEngine
import com.jarvis.assistant.ui.home.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground microphone service for Hands-Free Mode ("Hey Kall").
 * Manages audio focus, network connectivity recovery, wake lock, persistent notification,
 * Start/Stop/Pause/Resume controls, and truthful real-time state updates.
 */
class HandsFreeService : Service() {

    companion object {
        private const val TAG = "HandsFreeService"
        private const val CHANNEL_ID = "kall_hands_free_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.jarvis.assistant.action.HANDS_FREE_START"
        const val ACTION_STOP = "com.jarvis.assistant.action.HANDS_FREE_STOP"
        const val ACTION_PAUSE = "com.jarvis.assistant.action.HANDS_FREE_PAUSE"
        const val ACTION_RESUME = "com.jarvis.assistant.action.HANDS_FREE_RESUME"

        fun start(context: Context) {
            val intent = Intent(context, HandsFreeService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, HandsFreeService::class.java).apply { action = ACTION_STOP }
                )
            }
        }

        fun togglePause(context: Context) {
            val action = if (HandsFreeState.phase.value == HandsFreePhase.PAUSED) {
                ACTION_RESUME
            } else {
                ACTION_PAUSE
            }
            runCatching {
                context.startService(
                    Intent(context, HandsFreeService::class.java).apply { this.action = action }
                )
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var app: JarvisApp
    private lateinit var audioManager: AudioManager
    private lateinit var connectivityManager: ConnectivityManager

    private var ttsManager: KallTtsManager? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var isRunning = false

    @Volatile
    private var isPaused = false

    @Volatile
    private var awaitingCommand = false

    @Volatile
    private var isSpeaking = false

    override fun onCreate() {
        super.onCreate()
        app = application as JarvisApp
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        createNotificationChannel()
        ttsManager = KallTtsManager(this, app.preferences)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KALL::HandsFreeWakeLock")
        registerNetworkCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopHandsFree()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                isPaused = true
                awaitingCommand = false
                stopRecognizer()
                abandonAudioFocus()
                HandsFreeState.updatePhase(HandsFreePhase.PAUSED)
                updateNotification("Hands-Free Mode Paused")
                return START_STICKY
            }
            ACTION_RESUME -> {
                isPaused = false
                HandsFreeState.updatePhase(HandsFreePhase.WAKE_WORD)
                updateNotification("Listening for \"Hey Kall\"")
                scheduleListen(200)
                return START_STICKY
            }
            else -> {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    HandsFreeState.updateError("Microphone permission is required for Hands-Free Mode.")
                    HandsFreeState.updateServiceRunning(false)
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                    HandsFreeState.updateError("Speech recognition service is unavailable on this device.")
                    HandsFreeState.updateServiceRunning(false)
                    stopSelf()
                    return START_NOT_STICKY
                }

                startAsForeground("Listening for \"Hey Kall\"")
                isRunning = true
                isPaused = false
                HandsFreeState.isLiveSessionActive = false
                if (wakeLock?.isHeld == false) {
                    wakeLock?.acquire(60 * 60 * 1000L)
                }
                app.preferences.isHandsFreeEnabled = true
                HandsFreeState.updateError(null)
                HandsFreeState.updateServiceRunning(true)
                HandsFreeState.updatePhase(HandsFreePhase.WAKE_WORD)
                scheduleListen(250)
            }
        }
        return START_STICKY
    }

    private fun startAsForeground(statusText: String) {
        val notification = buildNotification(statusText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopHandsFree() {
        isRunning = false
        isPaused = false
        awaitingCommand = false
        app.preferences.isHandsFreeEnabled = false
        mainHandler.removeCallbacksAndMessages(null)
        stopRecognizer()
        ttsManager?.stop()
        abandonAudioFocus()
        HandsFreeState.updateServiceRunning(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun scheduleListen(delayMs: Long) {
        mainHandler.removeCallbacks(listenRunnable)
        if (isRunning && !isPaused && !isSpeaking) {
            mainHandler.postDelayed(listenRunnable, delayMs)
        }
    }

    private val listenRunnable = Runnable {
        if (!isRunning || isPaused || isSpeaking) return@Runnable
        if (HandsFreeState.isLiveSessionActive) {
            scheduleListen(2000)
            return@Runnable
        }
        startRecognizer()
    }

    private fun startRecognizer() {
        stopRecognizer()
        try {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(recognitionListener)
            }
            val sensitivity = app.preferences.wakeWordSensitivity
            val silenceMs = if (awaitingCommand) {
                (1100 - (sensitivity * 400)).toLong().coerceIn(550L, 1100L)
            } else {
                450L
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
            }
            HandsFreeState.updatePhase(
                if (awaitingCommand) HandsFreePhase.COMMAND_LISTENING else HandsFreePhase.WAKE_WORD
            )
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start SpeechRecognizer: ${e.message}")
            scheduleListen(1200)
        }
    }

    private fun stopRecognizer() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        } finally {
            speechRecognizer = null
        }
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}

        override fun onError(error: Int) {
            if (!isRunning || isPaused || isSpeaking) return
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    HandsFreeState.updateError("Microphone permission was revoked.")
                    stopHandsFree()
                }
                SpeechRecognizer.ERROR_AUDIO,
                SpeechRecognizer.ERROR_CLIENT,
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> scheduleListen(700)
                else -> scheduleListen(220)
            }
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val spoken = matches.firstOrNull()?.trim().orEmpty()
            if (spoken.isEmpty()) {
                scheduleListen(200)
                return
            }
            HandsFreeState.updateRecognizedSpeech(spoken)

            if (!awaitingCommand) {
                val wakeMatch = matches.firstOrNull { CommandEngine.containsWakeWord(it) }
                if (wakeMatch != null) {
                    val remainder = CommandEngine.stripWakeWordPrefix(wakeMatch)
                    if (remainder.isEmpty()) {
                        awaitingCommand = true
                        speakAndThen("Yes boss, KALL systems are online. How can I help you?") {
                            updateNotification("Listening for your command...")
                            scheduleListen(100)
                        }
                    } else {
                        executeSpokenCommand(remainder)
                    }
                } else {
                    scheduleListen(150)
                }
            } else {
                executeSpokenCommand(spoken)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            if (partial.isNotEmpty() && awaitingCommand) {
                HandsFreeState.updateRecognizedSpeech(partial)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun executeSpokenCommand(commandText: String) {
        stopRecognizer()
        HandsFreeState.updatePhase(HandsFreePhase.PROCESSING)
        updateNotification("Processing: $commandText")
        serviceScope.launch {
            val response = app.commandEngine.processCommand(commandText)
            HandsFreeState.updateActionMessage(response.actionSummary)
            app.chatRepository.addTurn(commandText, response.spokenText)

            if (response.shouldStopHandsFree) {
                speakAndThen(response.spokenText) { stopHandsFree() }
                return@launch
            }
            if (response.shouldPauseHandsFree) {
                speakAndThen(response.spokenText) {
                    isPaused = true
                    awaitingCommand = false
                    HandsFreeState.updatePhase(HandsFreePhase.PAUSED)
                    updateNotification("Hands-Free Mode Paused")
                }
                return@launch
            }

            awaitingCommand = response.keepListeningForConfirmation || app.preferences.isContinuousMode
            speakAndThen(response.spokenText) {
                val nextStatus = when {
                    response.keepListeningForConfirmation -> {
                        HandsFreeState.updatePhase(HandsFreePhase.AWAITING_CONFIRMATION)
                        "Waiting for your confirmation..."
                    }
                    awaitingCommand -> "Listening for follow-up..."
                    else -> "Listening for \"Hey Kall\""
                }
                updateNotification(nextStatus)
                scheduleListen(200)
            }
        }
    }

    private fun speakAndThen(text: String, onComplete: () -> Unit) {
        isSpeaking = true
        stopRecognizer()
        requestAudioFocus()
        HandsFreeState.updatePhase(HandsFreePhase.SPEAKING)
        ttsManager?.speak(text) {
            mainHandler.post {
                isSpeaking = false
                abandonAudioFocus()
                onComplete()
            }
        }
    }

    private fun requestAudioFocus() {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { }
            .build()
        audioFocusRequest = req
        audioManager.requestAudioFocus(req)
    }

    private fun abandonAudioFocus() {
        audioFocusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
        audioFocusRequest = null
    }

    private fun registerNetworkCallback() {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                HandsFreeState.updateNetworkOnline(true)
                if (isRunning && !isPaused) {
                    updateNotification(
                        if (awaitingCommand) "Online — Listening for command..."
                        else "Online — Listening for \"Hey Kall\""
                    )
                }
            }

            override fun onLost(network: Network) {
                HandsFreeState.updateNetworkOnline(false)
                if (isRunning && !isPaused) {
                    updateNotification("Offline — Local commands active")
                }
            }
        }
        networkCallback = callback
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching { connectivityManager.registerNetworkCallback(req, callback) }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "KALL Hands-Free Assistant",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Persistent notification while KALL Hands-Free Mode is active"
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    private fun updateNotification(contentText: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pauseOrResumeAction = if (isPaused) {
            val resumePi = PendingIntent.getService(
                this,
                1,
                Intent(this, HandsFreeService::class.java).apply { action = ACTION_RESUME },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            NotificationCompat.Action(0, "Resume", resumePi)
        } else {
            val pausePi = PendingIntent.getService(
                this,
                2,
                Intent(this, HandsFreeService::class.java).apply { action = ACTION_PAUSE },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            NotificationCompat.Action(0, "Pause", pausePi)
        }
        val stopPi = PendingIntent.getService(
            this,
            3,
            Intent(this, HandsFreeService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("KALL Hands-Free Assistant")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_mic)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(pauseOrResumeAction)
            .addAction(0, "Stop", stopPi)
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (isRunning && app.preferences.isHandsFreeEnabled) {
            val restartIntent = Intent(applicationContext, HandsFreeService::class.java).apply {
                action = ACTION_START
            }
            val pi = PendingIntent.getForegroundService(
                applicationContext,
                99,
                restartIntent,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
            )
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            try {
                am.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + 400,
                    pi
                )
            } catch (_: SecurityException) {
                am.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + 400,
                    pi
                )
            }
        }
    }

    override fun onDestroy() {
        isRunning = false
        networkCallback?.let { runCatching { connectivityManager.unregisterNetworkCallback(it) } }
        networkCallback = null
        abandonAudioFocus()
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
        mainHandler.removeCallbacksAndMessages(null)
        stopRecognizer()
        ttsManager?.shutdown()
        serviceScope.cancel()
        HandsFreeState.updateServiceRunning(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
