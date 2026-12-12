package com.jarvis.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.preferences.AppPreferences
import com.jarvis.assistant.memory.MemoryCategory
import com.jarvis.assistant.memory.MemoryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MemoryManagerTest {

    private lateinit var context: Context
    private lateinit var prefs: AppPreferences
    private lateinit var memoryManager: MemoryManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        prefs = AppPreferences(context)
        prefs.isMemoryEnabled = true
        prefs.isAutoLearnConsent = false
        memoryManager = MemoryManager(context, prefs)
        memoryManager.clearAllMemories()
    }

    @Test
    fun `saves, searches, updates, and deletes memories and fires live sync`() {
        var syncCallCount = 0
        var lastSyncedBlock = ""
        memoryManager.onMemoryUpdated = { block ->
            syncCallCount++
            lastSyncedBlock = block
        }

        val saveRes = memoryManager.saveMemory("favourite_song", "Believer", MemoryCategory.FAVOURITE_SONG)
        assertTrue(saveRes.isSuccess)
        assertEquals(1, syncCallCount)
        assertTrue(lastSyncedBlock.contains("Believer"))

        val searchHits = memoryManager.searchMemories("Believ")
        assertEquals(1, searchHits.size)
        assertEquals("favourite_song", searchHits.first().key)

        val updated = memoryManager.updateMemory(
            searchHits.first().id,
            "favourite_song",
            "Thunder",
            MemoryCategory.FAVOURITE_SONG
        )
        assertTrue(updated)
        assertEquals("Thunder", memoryManager.getFavouriteSong())

        val deleted = memoryManager.deleteMemoryByKey("favourite_song")
        assertTrue(deleted)
        assertNull(memoryManager.getFavouriteSong())
    }

    @Test
    fun `blocks saving sensitive secrets and passwords`() {
        val res = memoryManager.saveMemory("bank_pin", "1234", MemoryCategory.PERSONAL_FACT)
        assertTrue(res.isFailure)
        assertTrue(res.exceptionOrNull() is SecurityException)

        val otpRes = memoryManager.saveMemory("note", "my api key is abc", MemoryCategory.PREFERENCE)
        assertTrue(otpRes.isFailure)
    }

    @Test
    fun `auto-learn only stores usage when user gave consent`() {
        prefs.isAutoLearnConsent = false
        memoryManager.recordUsageIfConsented("recent_topic", "SpaceX", MemoryCategory.FREQUENT_COMMAND)
        assertNull(memoryManager.getMemoryByKey("recent_topic"))

        prefs.isAutoLearnConsent = true
        memoryManager.recordUsageIfConsented("recent_topic", "SpaceX", MemoryCategory.FREQUENT_COMMAND)
        assertNotNull(memoryManager.getMemoryByKey("recent_topic"))
        assertEquals("SpaceX", memoryManager.getMemoryByKey("recent_topic")?.value)
    }

    @Test
    fun `respects memory disabled setting`() {
        prefs.isMemoryEnabled = false
        val res = memoryManager.saveMemory("city", "Kochi", MemoryCategory.PERSONAL_FACT)
        assertFalse(res.isSuccess)
        assertTrue(memoryManager.searchMemories("city").isEmpty())
    }
}
