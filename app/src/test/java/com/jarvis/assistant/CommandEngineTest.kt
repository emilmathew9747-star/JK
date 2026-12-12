package com.jarvis.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.automation.DeviceControlManager
import com.jarvis.assistant.automation.WhatsAppManager
import com.jarvis.assistant.automation.YouTubeAutomationManager
import com.jarvis.assistant.command.CommandEngine
import com.jarvis.assistant.data.preferences.AppPreferences
import com.jarvis.assistant.memory.MemoryManager
import com.jarvis.assistant.network.GeminiRestClient
import com.jarvis.assistant.service.HandsFreeState
import com.jarvis.assistant.service.UiCommandEvent
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommandEngineTest {

    private lateinit var context: Context
    private lateinit var prefs: AppPreferences
    private lateinit var memoryManager: MemoryManager
    private lateinit var engine: CommandEngine

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        prefs = AppPreferences(context)
        prefs.isMemoryEnabled = true
        memoryManager = MemoryManager(context, prefs)
        memoryManager.clearAllMemories()

        engine = CommandEngine(
            context = context,
            preferences = prefs,
            memoryManager = memoryManager,
            youTubeManager = YouTubeAutomationManager(context, prefs),
            deviceControl = DeviceControlManager(context),
            whatsAppManager = WhatsAppManager(context),
            geminiRestClient = GeminiRestClient(prefs, memoryManager)
        )
    }

    @Test
    fun `strips wake word prefixes accurately`() {
        assertEquals("lock my phone", CommandEngine.stripWakeWordPrefix("Hey Kall, lock my phone"))
        assertEquals("play music", CommandEngine.stripWakeWordPrefix("Ok Kall play music"))
        assertTrue(CommandEngine.containsWakeWord("hey kall open settings"))
    }

    @Test
    fun `handles memory remember, recall, and forget commands`() = runBlocking {
        val rem = engine.processCommand("Hey Kall, my favourite song is Night Changes")
        assertTrue(rem.success)
        assertTrue(rem.spokenText.contains("Night Changes"))

        val recall = engine.processCommand("what is my favourite song")
        assertTrue(recall.success)
        assertTrue(recall.spokenText.contains("Night Changes"))

        val forget = engine.processCommand("forget memory favourite song")
        assertTrue(forget.success)
        assertTrue(memoryManager.getFavouriteSong() == null)
    }

    @Test
    fun `lock screen fails honestly and requests device admin when inactive`() = runBlocking {
        val eventDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { HandsFreeState.uiEvents.first() }
        val response = engine.processCommand("lock my phone")
        assertFalse(response.success)
        assertTrue(response.spokenText.contains("Screen Lock Admin", ignoreCase = true))
        val emitted = eventDeferred.await()
        assertTrue(emitted is UiCommandEvent.RequestDeviceAdmin)
    }

    @Test
    fun `media next and previous video dispatch cleanly`() = runBlocking {
        val nextResp = engine.processCommand("next video")
        assertTrue(nextResp.success)
        assertTrue(nextResp.actionSummary.contains("next video", ignoreCase = true))

        val prevResp = engine.processCommand("previous video")
        assertTrue(prevResp.success)
        assertTrue(prevResp.actionSummary.contains("previous video", ignoreCase = true))
    }

    @Test
    fun `whatsapp without permission reports missing contacts permission truthfully`() = runBlocking {
        val resp = engine.processCommand("send whatsapp message to Rahul saying hello")
        assertFalse(resp.success)
        assertTrue(resp.spokenText.contains("Contacts", ignoreCase = true) || resp.spokenText.contains("WhatsApp", ignoreCase = true))
    }

    @Test
    fun `brightness percentage matches actual write settings permission state`() = runBlocking {
        val resp = engine.processCommand("set brightness to 50 percent")
        if (engine.deviceControl.canWriteSystemSettings()) {
            assertTrue(resp.success)
            assertTrue(resp.spokenText.contains("50 percent"))
        } else {
            assertFalse(resp.success)
            assertTrue(resp.spokenText.contains("Modify System Settings", ignoreCase = true))
        }
    }

    @Test
    fun `battery saver explains Android restriction truthfully`() = runBlocking {
        val resp = engine.processCommand("turn on battery saver")
        assertTrue(resp.spokenText.contains("Battery Saver", ignoreCase = true))
    }
}
