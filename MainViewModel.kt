package com.jarvis.assistant.ui.home

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.command.CommandResponse
import com.jarvis.assistant.data.model.ConversationState
import com.jarvis.assistant.data.preferences.AppPreferences
import com.jarvis.assistant.data.repository.ChatRepository
import com.jarvis.assistant.network.LiveKitSessionManager
import com.jarvis.assistant.service.HandsFreeState
import com.jarvis.assistant.service.KallTtsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as JarvisApp
    private val preferences: AppPreferences = app.preferences
    private val chatRepository: ChatRepository = app.chatRepository
    private val liveKitSessionManager: LiveKitSessionManager = app.liveKitSessionManager
    private val tokenClient = app.liveKitTokenClient
    private var localTts: KallTtsManager? = null

    private val _isSessionOn = MutableStateFlow(false)
    val isSessionOn: StateFlow<Boolean> = _isSessionOn.asStateFlow()

    private val _conversationState = MutableStateFlow(ConversationState.IDLE)
    val conversationState: StateFlow<ConversationState> = _conversationState.asStateFlow()

    private val _isMicMuted = MutableStateFlow(preferences.isMicMuted)
    val isMicMuted: StateFlow<Boolean> = _isMicMuted.asStateFlow()

    private val _connectionStatus = MutableStateFlow("READY")
    val connectionStatus: StateFlow<String> = _connectionStatus.asStateFlow()

    private val _agentStatus = MutableStateFlow("LiveKit: Standby")
    val agentStatus: StateFlow<String> = _agentStatus.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _liveTime = MutableStateFlow("")
    val liveTime: StateFlow<String> = _liveTime.asStateFlow()

    private val _personalityName = MutableStateFlow(preferences.personality)
    val personalityName: StateFlow<String> = _personalityName.asStateFlow()

    private val _eventFlow = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val eventFlow: SharedFlow<String> = _eventFlow.asSharedFlow()

    private var timeClockJob: Job? = null
    private var connectJob: Job? = null

    init {
        startTimeClock()
    }

    private fun startTimeClock() {
        timeClockJob = viewModelScope.launch(Dispatchers.Default) {
            val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
            while (isActive) {
                _liveTime.value = sdf.format(Date())
                delay(1000)
            }
        }
    }

    fun refreshSettings() {
        _personalityName.value = preferences.personality
        _isMicMuted.value = preferences.isMicMuted
        if (liveKitSessionManager.isConnected()) {
            viewModelScope.launch {
                liveKitSessionManager.setMicMuted(preferences.isMicMuted)
            }
        }
    }

    fun toggleSession() {
        if (_isSessionOn.value) stopSession() else startSession()
    }

    companion object {
        fun buildSessionRoomName(baseRoom: String, nowMs: Long = System.currentTimeMillis()): String {
            val cleanBase = baseRoom.trim().replace(Regex("[^a-zA-Z0-9_-]"), "-")
                .trim('-')
                .take(50)
                .ifBlank { com.jarvis.assistant.data.model.GeminiConstants.DEFAULT_ROOM_NAME }
            val suffix = (nowMs % 1_000_000L).toString().padStart(6, '0')
            return "$cleanBase-$suffix"
        }

        fun buildParticipantName(modelName: String = Build.MODEL, nowMs: Long = System.currentTimeMillis()): String {
            val cleanModel = modelName.replace(Regex("[^a-zA-Z0-9_-]"), "").take(16).ifEmpty { "android" }
            val suffix = (nowMs % 1_000_000L).toString().padStart(6, '0')
            return "kall-$cleanModel-$suffix"
        }
    }

    private fun startSession() {
        val backendUrl = preferences.backendBaseUrl
        if (backendUrl.isBlank()) {
            _eventFlow.tryEmit("Please configure your LiveKit Backend URL in Settings first.")
            return
        }

        connectJob?.cancel()
        if (HandsFreeState.isServiceRunning.value) {
            com.jarvis.assistant.service.HandsFreeService.stop(app)
        }
        _isSessionOn.value = true
        HandsFreeState.isLiveSessionActive = true
        _connectionStatus.value = "FETCHING TOKEN..."
        _agentStatus.value = "Requesting LiveKit token..."
        _conversationState.value = ConversationState.THINKING

        val nowMs = System.currentTimeMillis()
        val sessionRoom = buildSessionRoomName(preferences.liveKitRoomName, nowMs)
        val participantName = buildParticipantName(Build.MODEL, nowMs)
        val memoryBlock = app.memoryManager.buildPromptMemoryBlock()

        connectJob = viewModelScope.launch {
            val tokenResult = tokenClient.fetchToken(
                backendBaseUrl = backendUrl,
                authToken = preferences.backendAuthToken,
                roomName = sessionRoom,
                participantName = participantName,
                userName = preferences.userName.ifBlank { "Boss" },
                personality = preferences.personality,
                memoryBlock = memoryBlock,
                model = preferences.liveKitModel,
                voice = preferences.liveKitVoice
            )

            tokenResult.fold(
                onSuccess = { tok ->
                    if (!_isSessionOn.value) return@fold
                    val listener = object : LiveKitSessionManager.Listener {
                        override fun onConnectionStatusChanged(status: String) {
                            _connectionStatus.value = status
                        }

                        override fun onAgentStatusChanged(status: String) {
                            _agentStatus.value = "LiveKit: $status"
                        }

                        override fun onConversationStateChanged(state: ConversationState) {
                            _conversationState.value = state
                        }

                        override fun onAudioLevelChanged(level: Float) {
                            _audioLevel.value = level
                        }

                        override fun onTranscriptionTurn(speaker: String, text: String, isLocal: Boolean) {
                            if (isLocal) {
                                HandsFreeState.updateRecognizedSpeech(text)
                                app.memoryManager.shortTerm.addTurn(text, "")
                            } else {
                                chatRepository.addTurn(
                                    userText = HandsFreeState.lastRecognizedSpeech.value.ifBlank { "Voice input" },
                                    jarvisText = text
                                )
                            }
                        }

                        override fun onError(message: String) {
                            _eventFlow.tryEmit(message)
                        }

                        override suspend fun onExecuteCommand(command: String, category: String): CommandResponse {
                            HandsFreeState.updateRecognizedSpeech(command)
                            val response = app.commandEngine.processCommand(command)
                            HandsFreeState.updateActionMessage(response.actionSummary)
                            chatRepository.addTurn(command, response.spokenText)
                            return response
                        }
                    }

                    val connRes = liveKitSessionManager.connect(
                        livekitUrl = tok.livekitUrl,
                        token = tok.token,
                        micMuted = preferences.isMicMuted,
                        listener = listener
                    )
                    if (connRes.isFailure) {
                        _isSessionOn.value = false
                        HandsFreeState.isLiveSessionActive = false
                        _connectionStatus.value = "OFFLINE"
                        _conversationState.value = ConversationState.IDLE
                    }
                },
                onFailure = { err ->
                    _isSessionOn.value = false
                    HandsFreeState.isLiveSessionActive = false
                    _connectionStatus.value = "OFFLINE"
                    _agentStatus.value = "LiveKit: Token error"
                    _conversationState.value = ConversationState.IDLE
                    _eventFlow.tryEmit(err.message ?: "Unable to obtain LiveKit token.")
                }
            )
        }
    }

    private fun stopSession() {
        connectJob?.cancel()
        connectJob = null
        _isSessionOn.value = false
        HandsFreeState.isLiveSessionActive = false
        liveKitSessionManager.disconnect()
        _conversationState.value = ConversationState.IDLE
        _connectionStatus.value = "READY"
        _agentStatus.value = "LiveKit: Standby"
        _audioLevel.value = 0f
    }

    fun toggleMicMute() {
        val newMuted = !_isMicMuted.value
        _isMicMuted.value = newMuted
        preferences.isMicMuted = newMuted
        if (liveKitSessionManager.isConnected()) {
            viewModelScope.launch {
                liveKitSessionManager.setMicMuted(newMuted)
            }
        }
        _eventFlow.tryEmit(if (newMuted) "Microphone Muted" else "Microphone Unmuted")
    }

    fun executeTextCommand(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return
        viewModelScope.launch {
            HandsFreeState.updateRecognizedSpeech(text)
            val response = app.commandEngine.processCommand(text)
            HandsFreeState.updateActionMessage(response.actionSummary)
            chatRepository.addTurn(text, response.spokenText)
            _eventFlow.tryEmit(response.spokenText)
            if (localTts == null) {
                localTts = KallTtsManager(app, preferences)
            }
            localTts?.speak(response.spokenText)
        }
    }

    fun stopSessionIfActive() {
        if (_isSessionOn.value) stopSession()
    }

    override fun onCleared() {
        super.onCleared()
        timeClockJob?.cancel()
        localTts?.shutdown()
        stopSession()
    }
}
