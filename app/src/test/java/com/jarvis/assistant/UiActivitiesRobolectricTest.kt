package com.jarvis.assistant

import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import com.jarvis.assistant.data.model.GeminiConstants
import com.jarvis.assistant.ui.memory.MemoryActivity
import com.jarvis.assistant.ui.settings.SettingsActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UiActivitiesRobolectricTest {

    @Test
    fun `SettingsActivity renders LiveKit defaults and all 12 Permission Center items`() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val activity = controller.get()

        val spinnerModel = activity.findViewById<Spinner>(R.id.spinnerModel)
        assertEquals(GeminiConstants.LIVEKIT_DEFAULT_MODEL, spinnerModel.selectedItem)

        val permissionContainer = activity.findViewById<LinearLayout>(R.id.permissionCenterContainer)
        assertEquals(12, permissionContainer.childCount)
    }

    @Test
    fun `MemoryActivity renders and filters memories via search bar`() {
        val app = JarvisApp.instance
        app.preferences.isMemoryEnabled = true
        app.memoryManager.clearAllMemories()
        app.memoryManager.saveMemory("favorite_color", "Cyan", com.jarvis.assistant.memory.MemoryCategory.PREFERENCE)
        app.memoryManager.saveMemory("hometown", "Kochi", com.jarvis.assistant.memory.MemoryCategory.PERSONAL_FACT)

        val controller = Robolectric.buildActivity(MemoryActivity::class.java).setup()
        val activity = controller.get()

        val rv = activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rvMemories)
        assertEquals(2, rv.adapter?.itemCount)

        val searchBox = activity.findViewById<EditText>(R.id.etSearchMemory)
        searchBox.setText("Cyan")
        assertEquals(1, rv.adapter?.itemCount)

        searchBox.setText("nonexistent_entry_xyz")
        val emptyView = activity.findViewById<TextView>(R.id.tvEmptyMemory)
        assertTrue(emptyView.visibility == android.view.View.VISIBLE)
    }
}
