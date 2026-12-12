package com.jarvis.assistant.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jarvis.assistant.command.CommandResponse
import com.jarvis.assistant.data.model.ConversationState
import com.twilio.audioswitch.AudioDevice
import io.livekit.android.AudioOptions
import io.livekit.android.LiveKit
import io.livekit.android.LiveKitOverrides
import io.livekit.android.audio.AudioSwitchHandler
import io.livekit.android.events.RoomEvent
import io.livekit.android.room.Room
import io.livekit.android.room.track.DataPublishReliability
import io.livekit.android.room.track.RemoteAudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages the Android App <-> LiveKit WebRTC <-> LiveKit Agent <-> Gemini Live API session.
 *
 * Responsibilities:
 * - Connects to LiveKit rooms using backend-generated JWT tokens
 * - Streams real-time microphone audio and receives low-latency Gemini Live agent audio
 * - Tracks agent presence, turn states, interruptions, and audio levels for the Orb
 * - Bridges `kall_command` -> Android native automation -> `kall_result` over reliable Data Channels
 * - Syncs updated memory context (`kall_memory_sync`) during live sessions
 * - Monitors network changes and handles disconnects/reconnections safely
 */
class LiveKitSessionManager(
    private val context: Context
) {
    interface Listener {
        fun onConnectionStatusChanged(status: String)
        fun onAgentStatusChanged(status: String)
        fun onConversationStateChanged(state: ConversationState)
        fun onAudioLevelChanged(level: Float)
        fun onTranscriptionTurn(speaker: String, text: String, isLocal: Boolean)
        fun onError(message: String)
        suspend fun onExecuteCommand(command: String, category: String): CommandResponse
    }

    companion object {
        private const val TAG = "LiveKitSessionManager"
        const val TOPIC_COMMAND = "kall_command"
        const val TOPIC_RESULT = "kall_result"
        const val TOPIC_MEMORY_SYNC = "kall_memory_sync"
    }

    private val appContext = context.applicationContext
    private val gson = Gson()
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    @Volatile
    private var room: Room? = null
    private var audioSwitchHandler: AudioSwitchHandler? = null
    private var sessionScope: CoroutineScope? = null
    private var eventsJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val isActiveSession = AtomicBoolean(false)
    private var currentListener: Listener? = null

    fun isConnected(): Boolean = isActiveSession.get() && room?.state == Room.State.CONNECTED

    suspend fun connect(
        livekitUrl: String,
        token: String,
        micMuted: Boolean,
        listener: Listener
    ): Result<Unit> = withContext(Dispatchers.Main) {
        disconnect()

        currentListener = listener
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        sessionScope = scope
        isActiveSession.set(true)

        registerNetworkObserver()
        listener.onConnectionStatusChanged("CONNECTING...")
        listener.onAgentStatusChanged("Waiting for agent...")

        val handler = AudioSwitchHandler(appContext).apply {
            preferredDeviceList = listOf(
                AudioDevice.BluetoothHeadset::class.java,
                AudioDevice.WiredHeadset::class.java,
                AudioDevice.Speakerphone::class.java,
                AudioDevice.Earpiece::class.java
            )
            forceHandleAudioRouting = true
            manageAudioFocus = true
        }
        audioSwitchHandler = handler

        val lkRoom = LiveKit.create(
            appContext = appContext,
            overrides = LiveKitOverrides(
                audioOptions = AudioOptions(audioHandler = handler)
            )
        )
        room = lkRoom

        eventsJob = scope.launch {
            lkRoom.events.events.collect { event ->
                handleRoomEvent(lkRoom, event, listener)
            }
        }

        return@withContext try {
            lkRoom.connect(url = livekitUrl, token = token)
            ensureSpeakerOutputIfNoHeadset()
            val micOk = try {
                lkRoom.localParticipant.setMicrophoneEnabled(!micMuted)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to enable mic right away: ${e.message}")
                false
            }
            if (!micMuted && !micOk) {
                listener.onError("Connected to LiveKit, but microphone track could not be started.")
            }

            listener.onConnectionStatusChanged("LIVE (LIVEKIT)")
            updateAgentPresence(lkRoom, listener)
            listener.onConversationStateChanged(ConversationState.LISTENING)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "LiveKit connect failed: ${e.message}", e)
            val errMsg = "LiveKit connection failed: ${e.localizedMessage ?: "Unknown error"}"
            listener.onError(errMsg)
            disconnect()
            Result.failure(IllegalStateException(errMsg, e))
        }
    }

    @OptIn(io.livekit.android.annotations.Beta::class)
    private fun handleRoomEvent(room: Room, event: RoomEvent, listener: Listener) {
        when (event) {
            is RoomEvent.Connected -> {
                listener.onConnectionStatusChanged("LIVE (LIVEKIT)")
                updateAgentPresence(room, listener)
            }

            is RoomEvent.ParticipantConnected -> {
                updateAgentPresence(room, listener)
            }

            is RoomEvent.ParticipantDisconnected -> {
                updateAgentPresence(room, listener)
                if (room.remoteParticipants.isEmpty()) {
                    listener.onConversationStateChanged(ConversationState.IDLE)
                }
            }

            is RoomEvent.Reconnecting -> {
                listener.onConnectionStatusChanged("RECONNECTING...")
                listener.onAgentStatusChanged("Reconnecting WebRTC...")
                listener.onConversationStateChanged(ConversationState.THINKING)
            }

            is RoomEvent.Reconnected -> {
                listener.onConnectionStatusChanged("LIVE (LIVEKIT)")
                updateAgentPresence(room, listener)
                listener.onConversationStateChanged(ConversationState.LISTENING)
            }

            is RoomEvent.Disconnected -> {
                if (isActiveSession.get()) {
                    val reasonText = event.error?.localizedMessage ?: event.reason.name
                    listener.onConnectionStatusChanged("OFFLINE")
                    listener.onAgentStatusChanged("Disconnected ($reasonText)")
                    listener.onConversationStateChanged(ConversationState.IDLE)
                    if (event.error != null) {
                        listener.onError("LiveKit disconnected: $reasonText")
                    }
                }
            }

            is RoomEvent.FailedToConnect -> {
                listener.onConnectionStatusChanged("OFFLINE")
                listener.onAgentStatusChanged("Connection failed")
                listener.onError("LiveKit connection error: ${event.error.localizedMessage ?: "Failed"}")
            }

            is RoomEvent.ActiveSpeakersChanged -> {
                val localIdentity = room.localParticipant.identity
                val remoteSpeaker = event.speakers.firstOrNull { it.identity != localIdentity }
                val localSpeaker = event.speakers.firstOrNull { it.identity == localIdentity }

                when {
                    localSpeaker != null -> {
                        // Local speech (including barge-in / interruption while agent speaks)
                        listener.onConversationStateChanged(ConversationState.LISTENING)
                        listener.onAudioLevelChanged(localSpeaker.audioLevel.coerceIn(0.15f, 1f))
                    }
                    remoteSpeaker != null -> {
                        listener.onConversationStateChanged(ConversationState.SPEAKING)
                        listener.onAudioLevelChanged(remoteSpeaker.audioLevel.coerceIn(0.2f, 1f))
                    }
                    else -> {
                        listener.onAudioLevelChanged(0.05f)
                        if (room.state == Room.State.CONNECTED) {
                            listener.onConversationStateChanged(ConversationState.LISTENING)
                        }
                    }
                }
            }

            is RoomEvent.TranscriptionReceived -> {
                val isLocal = event.participant?.identity == room.localParticipant.identity
                val finalSegments = event.transcriptionSegments.filter { it.final && it.text.isNotBlank() }
                if (finalSegments.isNotEmpty()) {
                    val text = finalSegments.joinToString(" ") { it.text.trim() }.trim()
                    if (text.isNotEmpty()) {
                        val speaker = if (isLocal) "You" else "KALL"
                        listener.onTranscriptionTurn(speaker, text, isLocal)
                    }
                }
            }

            is RoomEvent.TrackSubscribed -> {
                val track = event.track
                if (track is RemoteAudioTrack) {
                    track.setVolume(1.0)
                    ensureSpeakerOutputIfNoHeadset()
                }
            }

            is RoomEvent.DataReceived -> {
                if (event.topic == TOPIC_COMMAND) {
                    handleIncomingCommand(room, event.data, listener)
                }
            }

            else -> Unit
        }
    }

    private fun updateAgentPresence(room: Room, listener: Listener) {
        val count = room.remoteParticipants.size
        if (count > 0) {
            val agentId = room.remoteParticipants.values.firstOrNull()?.identity?.value ?: "KALL Agent"
            listener.onAgentStatusChanged("Agent online ($agentId)")
        } else {
            listener.onAgentStatusChanged("Waiting for KALL Agent...")
        }
    }

    private fun handleIncomingCommand(room: Room, data: ByteArray, listener: Listener) {
        val raw = String(data, Charsets.UTF_8)
        val (reqId, command, category) = try {
            val obj = JsonParser.parseString(raw).asJsonObject
            Triple(
                obj.get("id")?.asString?.trim().orEmpty(),
                obj.get("command")?.asString?.trim().orEmpty(),
                obj.get("category")?.asString?.trim().orEmpty().ifEmpty { "general" }
            )
        } catch (e: Exception) {
            Log.e(TAG, "Malformed kall_command payload: ${e.message}")
            return
        }

        if (reqId.isEmpty()) {
            Log.w(TAG, "Ignoring kall_command without request id")
            return
        }

        sessionScope?.launch {
            listener.onConversationStateChanged(ConversationState.THINKING)
            val result = if (command.isEmpty()) {
                CommandResponse(
                    spokenText = "Empty command received.",
                    actionSummary = "Rejected empty command",
                    success = false
                )
            } else {
                try {
                    listener.onExecuteCommand(command, category)
                } catch (e: Exception) {
                    Log.e(TAG, "Error executing Android command '$command': ${e.message}", e)
                    CommandResponse(
                        spokenText = "Failed to execute command: ${e.localizedMessage ?: "Error"}",
                        actionSummary = "Execution error",
                        success = false
                    )
                }
            }

            val payload = mapOf(
                "id" to reqId,
                "success" to result.success,
                "spokenText" to result.spokenText,
                "actionSummary" to result.actionSummary
            )
            val bytes = gson.toJson(payload).toByteArray(Charsets.UTF_8)
            try {
                room.localParticipant.publishData(
                    data = bytes,
                    reliability = DataPublishReliability.RELIABLE,
                    topic = TOPIC_RESULT
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed publishing kall_result: ${e.message}")
            }
        }
    }

    suspend fun setMicMuted(muted: Boolean): Boolean {
        val lkRoom = room ?: return false
        return try {
            lkRoom.localParticipant.setMicrophoneEnabled(!muted)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error toggling LiveKit microphone: ${e.message}")
            false
        }
    }

    suspend fun syncMemory(memoryBlock: String) {
        val lkRoom = room ?: return
        if (lkRoom.state != Room.State.CONNECTED) return
        val bytes = gson.toJson(mapOf("memoryBlock" to memoryBlock.take(4000)))
            .toByteArray(Charsets.UTF_8)
        try {
            lkRoom.localParticipant.publishData(
                data = bytes,
                reliability = DataPublishReliability.RELIABLE,
                topic = TOPIC_MEMORY_SYNC
            )
        } catch (e: Exception) {
            Log.w(TAG, "Unable to sync memory to LiveKit agent: ${e.message}")
        }
    }

    fun disconnect() {
        isActiveSession.set(false)
        unregisterNetworkObserver()

        eventsJob?.cancel()
        eventsJob = null

        try {
            room?.disconnect()
            room?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing LiveKit room: ${e.message}")
        } finally {
            room = null
        }

        runCatching { audioSwitchHandler?.stop() }
        audioSwitchHandler = null

        sessionScope?.cancel()
        sessionScope = null
        currentListener?.onConnectionStatusChanged("READY")
        currentListener?.onAgentStatusChanged("Standby")
        currentListener?.onConversationStateChanged(ConversationState.IDLE)
        currentListener?.onAudioLevelChanged(0f)
        currentListener = null
    }

    private fun ensureSpeakerOutputIfNoHeadset() {
        val handler = audioSwitchHandler ?: return
        runCatching {
            val devices = handler.availableAudioDevices
            val hasExternalHeadset = devices.any {
                it is AudioDevice.BluetoothHeadset || it is AudioDevice.WiredHeadset
            }
            if (!hasExternalHeadset) {
                val speaker = devices.firstOrNull { it is AudioDevice.Speakerphone }
                if (speaker != null && handler.selectedAudioDevice !is AudioDevice.Speakerphone) {
                    handler.selectDevice(speaker)
                }
            }
        }
    }

    private fun registerNetworkObserver() {
        if (networkCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                if (isActiveSession.get()) {
                    currentListener?.onConnectionStatusChanged("RECONNECTING...")
                    currentListener?.onAgentStatusChanged("Network lost — waiting to recover...")
                }
            }

            override fun onAvailable(network: Network) {
                if (isActiveSession.get() && room?.state == Room.State.CONNECTED) {
                    currentListener?.onConnectionStatusChanged("LIVE (LIVEKIT)")
                }
            }
        }
        networkCallback = callback
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching { connectivityManager.registerNetworkCallback(request, callback) }
    }

    private fun unregisterNetworkObserver() {
        networkCallback?.let { cb ->
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
    }
}
