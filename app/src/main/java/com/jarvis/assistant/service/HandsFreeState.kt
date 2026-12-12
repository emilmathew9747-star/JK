package com.jarvis.assistant.service

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

enum class HandsFreePhase(val label: String) {
    STOPPED("STOPPED"),
    PAUSED("PAUSED"),
    WAKE_WORD("LISTENING FOR 'HEY KALL'"),
    COMMAND_LISTENING("LISTENING FOR COMMAND"),
    PROCESSING("PROCESSING"),
    SPEAKING("SPEAKING"),
    AWAITING_CONFIRMATION("AWAITING CONFIRMATION")
}

/**
 * Truthful, real-time state holder shared between HandsFreeService, LiveKitSessionManager, and UI.
 * Never reports active unless the foreground service is actually running.
 */
object HandsFreeState {
    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _phase = MutableStateFlow(HandsFreePhase.STOPPED)
    val phase: StateFlow<HandsFreePhase> = _phase.asStateFlow()

    private val _lastRecognizedSpeech = MutableStateFlow("")
    val lastRecognizedSpeech: StateFlow<String> = _lastRecognizedSpeech.asStateFlow()

    private val _lastActionMessage = MutableStateFlow("")
    val lastActionMessage: StateFlow<String> = _lastActionMessage.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _isNetworkOnline = MutableStateFlow(true)
    val isNetworkOnline: StateFlow<Boolean> = _isNetworkOnline.asStateFlow()

    private val _uiEvents = MutableSharedFlow<UiCommandEvent>(extraBufferCapacity = 16)
    val uiEvents: SharedFlow<UiCommandEvent> = _uiEvents.asSharedFlow()

    // Pause wake-word SpeechRecognizer when LiveKit voice session holds the mic
    @Volatile
    var isLiveSessionActive: Boolean = false

    fun updateServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
        if (!running) {
            _phase.value = HandsFreePhase.STOPPED
        }
    }

    fun updatePhase(phase: HandsFreePhase) {
        _phase.value = phase
    }

    fun updateRecognizedSpeech(text: String) {
        _lastRecognizedSpeech.value = text
    }

    fun updateActionMessage(message: String) {
        _lastActionMessage.value = message
    }

    fun updateError(error: String?) {
        _lastError.value = error
    }

    fun updateNetworkOnline(online: Boolean) {
        _isNetworkOnline.value = online
    }

    fun emitUiEvent(event: UiCommandEvent) {
        _uiEvents.tryEmit(event)
    }
}

sealed class UiCommandEvent {
    data class ShowYouTubeResults(val query: String) : UiCommandEvent()
    data class RequestRuntimePermission(val permission: String, val rationale: String) : UiCommandEvent()
    data class RequestDeviceAdmin(val rationale: String) : UiCommandEvent()
    data class ShowInfo(val message: String) : UiCommandEvent()
}
