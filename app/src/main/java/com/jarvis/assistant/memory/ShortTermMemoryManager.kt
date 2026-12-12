package com.jarvis.assistant.memory

/**
 * Holds active session context: recent turns, last media/artist, last contact,
 * current task progress, and any pending confirmation action.
 */
class ShortTermMemoryManager {

    data class ConversationTurn(
        val userText: String,
        val assistantText: String,
        val timestamp: Long = System.currentTimeMillis()
    )

    sealed class PendingConfirmation {
        data class SendWhatsAppMessage(
            val contactName: String,
            val phoneNumber: String,
            val message: String
        ) : PendingConfirmation()

        data class ChooseWhatsAppContact(
            val candidates: List<Pair<String, String>>, // name to phone
            val message: String?,
            val isCall: Boolean,
            val isVideoCall: Boolean
        ) : PendingConfirmation()

        data class SavePersonalMemory(
            val key: String,
            val value: String,
            val category: MemoryCategory
        ) : PendingConfirmation()
    }

    private val recentTurns = ArrayDeque<ConversationTurn>(MAX_TURNS)

    @Volatile var lastArtistOrTopic: String? = null
    @Volatile var lastYouTubeQuery: String? = null
    @Volatile var lastSelectedVideoId: String? = null
    @Volatile var lastSelectedVideoTitle: String? = null
    @Volatile var lastContactName: String? = null
    @Volatile var currentTaskDescription: String? = null
    @Volatile var pendingConfirmation: PendingConfirmation? = null

    companion object {
        private const val MAX_TURNS = 15
    }

    @Synchronized
    fun addTurn(userText: String, assistantText: String) {
        if (recentTurns.size >= MAX_TURNS) {
            recentTurns.removeFirst()
        }
        recentTurns.addLast(ConversationTurn(userText, assistantText))
    }

    @Synchronized
    fun getRecentTurns(limit: Int = 6): List<ConversationTurn> {
        return recentTurns.takeLast(limit)
    }

    @Synchronized
    fun clear() {
        recentTurns.clear()
        lastArtistOrTopic = null
        lastYouTubeQuery = null
        lastSelectedVideoId = null
        lastSelectedVideoTitle = null
        lastContactName = null
        currentTaskDescription = null
        pendingConfirmation = null
    }

    fun buildContextSummary(): String {
        val sb = StringBuilder()
        lastArtistOrTopic?.let { sb.append("Last music/artist topic: $it\n") }
        lastYouTubeQuery?.let { sb.append("Last YouTube search: $it\n") }
        lastContactName?.let { sb.append("Last contact referenced: $it\n") }
        currentTaskDescription?.let { sb.append("Current task: $it\n") }
        val turns = getRecentTurns(4)
        if (turns.isNotEmpty()) {
            sb.append("Recent conversation:\n")
            turns.forEach { t ->
                sb.append("User: ${t.userText}\nKALL: ${t.assistantText}\n")
            }
        }
        return sb.toString().trim()
    }
}
