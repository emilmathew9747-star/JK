package com.jarvis.assistant

import android.app.Application
import com.jarvis.assistant.automation.DeviceControlManager
import com.jarvis.assistant.automation.WhatsAppManager
import com.jarvis.assistant.automation.YouTubeAutomationManager
import com.jarvis.assistant.command.CommandEngine
import com.jarvis.assistant.data.preferences.AppPreferences
import com.jarvis.assistant.data.repository.ChatRepository
import com.jarvis.assistant.memory.MemoryManager
import com.jarvis.assistant.network.GeminiRestClient
import com.jarvis.assistant.network.LiveKitSessionManager
import com.jarvis.assistant.network.LiveKitTokenClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class JarvisApp : Application() {

    lateinit var preferences: AppPreferences
        private set
    lateinit var chatRepository: ChatRepository
        private set
    lateinit var memoryManager: MemoryManager
        private set
    lateinit var youTubeManager: YouTubeAutomationManager
        private set
    lateinit var deviceControlManager: DeviceControlManager
        private set
    lateinit var whatsAppManager: WhatsAppManager
        private set
    lateinit var geminiRestClient: GeminiRestClient
        private set
    lateinit var commandEngine: CommandEngine
        private set
    lateinit var liveKitTokenClient: LiveKitTokenClient
        private set
    lateinit var liveKitSessionManager: LiveKitSessionManager
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        instance = this
        preferences = AppPreferences(this)
        chatRepository = ChatRepository(preferences)
        memoryManager = MemoryManager(this, preferences)
        youTubeManager = YouTubeAutomationManager(this, preferences)
        deviceControlManager = DeviceControlManager(this)
        whatsAppManager = WhatsAppManager(this)
        geminiRestClient = GeminiRestClient(preferences, memoryManager)
        liveKitTokenClient = LiveKitTokenClient()
        liveKitSessionManager = LiveKitSessionManager(this)

        commandEngine = CommandEngine(
            context = this,
            preferences = preferences,
            memoryManager = memoryManager,
            youTubeManager = youTubeManager,
            deviceControl = deviceControlManager,
            whatsAppManager = whatsAppManager,
            geminiRestClient = geminiRestClient
        )

        memoryManager.onMemoryUpdated = { memoryBlock ->
            if (liveKitSessionManager.isConnected()) {
                appScope.launch {
                    liveKitSessionManager.syncMemory(memoryBlock)
                }
            }
        }
    }

    companion object {
        lateinit var instance: JarvisApp
            private set
    }
}
