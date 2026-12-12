package com.jarvis.assistant.command

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Settings
import android.view.KeyEvent
import com.jarvis.assistant.automation.DeviceControlManager
import com.jarvis.assistant.automation.WhatsAppManager
import com.jarvis.assistant.automation.YouTubeAutomationManager
import com.jarvis.assistant.data.preferences.AppPreferences
import com.jarvis.assistant.memory.MemoryCategory
import com.jarvis.assistant.memory.MemoryManager
import com.jarvis.assistant.memory.ShortTermMemoryManager
import com.jarvis.assistant.network.GeminiRestClient
import com.jarvis.assistant.service.HandsFreeState
import com.jarvis.assistant.service.KallAccessibilityService
import com.jarvis.assistant.service.KallNotificationListenerService
import com.jarvis.assistant.service.UiCommandEvent
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CommandResponse(
    val spokenText: String,
    val actionSummary: String,
    val success: Boolean = true,
    val shouldStopHandsFree: Boolean = false,
    val shouldPauseHandsFree: Boolean = false,
    val keepListeningForConfirmation: Boolean = false
)

/**
 * Central Natural-Language Command Engine for KALL.
 * Validates inputs, checks permissions, dispatches real Android actions,
 * and returns truthful success/failure results to LiveKit Agent and UI.
 */
class CommandEngine(
    private val context: Context,
    private val preferences: AppPreferences,
    val memoryManager: MemoryManager,
    val youTubeManager: YouTubeAutomationManager,
    val deviceControl: DeviceControlManager,
    val whatsAppManager: WhatsAppManager,
    private val geminiRestClient: GeminiRestClient
) {

    suspend fun processCommand(rawInput: String): CommandResponse {
        val cleaned = stripWakeWordPrefix(rawInput.trim())
        if (cleaned.isEmpty()) {
            return CommandResponse(
                spokenText = "Yes boss, KALL systems are online. How can I assist you?",
                actionSummary = "Wake word acknowledged"
            )
        }
        val lower = cleaned.lowercase(Locale.getDefault())

        // 1. Handle any pending confirmation first
        val pending = memoryManager.shortTerm.pendingConfirmation
        if (pending != null) {
            return handlePendingConfirmation(pending, cleaned, lower)
        }

        // 2. Hands-free lifecycle commands
        if (lower.contains("go to sleep") || lower.contains("stop listening") ||
            lower.contains("disable hands free") || lower.contains("disable hands-free")
        ) {
            return CommandResponse(
                spokenText = "Going to sleep, boss. Say Hey Kall or toggle Hands-Free Mode when you need me.",
                actionSummary = "Stopping Hands-Free Mode",
                shouldStopHandsFree = true
            )
        }
        if (lower.contains("pause listening")) {
            return CommandResponse(
                spokenText = "Pausing listening, boss.",
                actionSummary = "Paused Hands-Free Mode",
                shouldPauseHandsFree = true
            )
        }
        if (lower.contains("activate hands-free") || lower.contains("activate hands free") ||
            lower.contains("start hands free")
        ) {
            return CommandResponse(
                spokenText = "Hands-Free Mode is active, boss.",
                actionSummary = "Hands-Free Mode active"
            )
        }

        // 3. Memory commands
        if (lower.startsWith("remember that ") || lower.startsWith("save that ") ||
            lower.startsWith("my favourite song is ") || lower.startsWith("my favorite song is ")
        ) {
            return handleRememberCommand(cleaned, lower)
        }
        if (lower.startsWith("forget memory ") || lower.startsWith("forget that ") || lower.startsWith("delete memory ")) {
            return handleForgetMemory(cleaned, lower)
        }
        if (lower.contains("what do you remember") ||
            lower.contains("what is my favourite song") ||
            lower.contains("what is my favorite song")
        ) {
            return handleRecallMemory(lower)
        }

        // 4. WhatsApp / messaging commands
        if (lower.contains("whatsapp") ||
            lower.startsWith("send a message to ") ||
            lower.startsWith("send message to ") ||
            lower.startsWith("sent a message to ") ||
            lower.startsWith("sent message to ") ||
            lower.startsWith("message ")
        ) {
            return handleWhatsAppCommand(cleaned, lower)
        }

        // 4b. Screen & Touch UI Automation + YouTube Subscribe + Browser Sites
        tryUiAndBrowserCommand(cleaned, lower)?.let { return it }

        // 5. YouTube & Media playback commands
        if (isMediaControlCommand(lower)) {
            return handleMediaControl(lower)
        }
        if (isYouTubeOrPlayCommand(lower)) {
            return handleYouTubeCommand(cleaned, lower)
        }

        // 6. Device Controls
        tryDeviceControl(cleaned, lower)?.let { return it }

        // 7. Additional Assistant Features
        tryAdditionalFeature(cleaned, lower)?.let { return it }

        // 8. General AI Question Answering via Gemini REST fallback
        val aiResult = geminiRestClient.askQuestion(cleaned)
        return aiResult.fold(
            onSuccess = { reply ->
                memoryManager.shortTerm.addTurn(cleaned, reply)
                CommandResponse(reply, "Answered via Gemini AI", success = true)
            },
            onFailure = { err ->
                CommandResponse(err.message ?: "Unable to answer right now.", "AI request failed", success = false)
            }
        )
    }

    private suspend fun handlePendingConfirmation(
        pending: ShortTermMemoryManager.PendingConfirmation,
        raw: String,
        lower: String
    ): CommandResponse {
        val norm = lower.replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        val isYes = listOf(
            "yes", "yeah", "yep", "yup", "confirm", "send it", "send", "do it",
            "okay", "ok", "sure", "go ahead", "proceed", "please send", "haan", "bhej do"
        ).any { norm == it || norm.startsWith("$it ") || norm.contains(" $it") }
        val isNo = listOf("no", "nope", "cancel", "stop", "dont", "do not", "mat bhejo", "nahi")
            .any { norm == it || norm.startsWith("$it ") }

        when (pending) {
            is ShortTermMemoryManager.PendingConfirmation.SendWhatsAppMessage -> {
                if (isYes) {
                    memoryManager.shortTerm.pendingConfirmation = null
                    val res = whatsAppManager.openChatWithMessage(
                        pending.contactName,
                        pending.phoneNumber,
                        pending.message
                    )
                    if (res.success) {
                        memoryManager.recordUsageIfConsented(
                            "frequent_contact_${pending.contactName.lowercase()}",
                            pending.contactName,
                            MemoryCategory.PREFERENCE
                        )
                    }
                    return CommandResponse(
                        spokenText = res.message,
                        actionSummary = "WhatsApp -> ${pending.contactName}",
                        success = res.success
                    )
                } else if (isNo) {
                    memoryManager.shortTerm.pendingConfirmation = null
                    return CommandResponse(
                        "Okay boss, cancelled sending the WhatsApp message.",
                        "WhatsApp send cancelled",
                        success = true
                    )
                }
                return CommandResponse(
                    "Boss, should I send this WhatsApp message to ${pending.contactName}? Say yes to send or no to cancel.",
                    "Awaiting WhatsApp confirmation",
                    success = true,
                    keepListeningForConfirmation = true
                )
            }

            is ShortTermMemoryManager.PendingConfirmation.ChooseWhatsAppContact -> {
                if (isNo) {
                    memoryManager.shortTerm.pendingConfirmation = null
                    return CommandResponse("Cancelled WhatsApp action.", "Cancelled", success = true)
                }
                val chosen = matchCandidateByReply(pending.candidates, raw, lower)
                if (chosen == null) {
                    return CommandResponse(
                        "Please say the number or full name of the contact, or say cancel.",
                        "Awaiting contact choice",
                        success = true,
                        keepListeningForConfirmation = true
                    )
                }
                memoryManager.shortTerm.pendingConfirmation = null
                memoryManager.shortTerm.lastContactName = chosen.first
                return if (pending.isCall) {
                    val res = whatsAppManager.initiateWhatsAppCall(chosen.first, chosen.second, pending.isVideoCall)
                    CommandResponse(res.message, "WhatsApp call -> ${chosen.first}", success = res.success)
                } else if (!pending.message.isNullOrBlank()) {
                    askWhatsAppSendConfirmation(chosen.first, chosen.second, pending.message)
                } else {
                    val res = whatsAppManager.openChatWithMessage(chosen.first, chosen.second, null)
                    CommandResponse(res.message, "Opened WhatsApp chat with ${chosen.first}", success = res.success)
                }
            }

            is ShortTermMemoryManager.PendingConfirmation.SavePersonalMemory -> {
                memoryManager.shortTerm.pendingConfirmation = null
                return if (isYes) {
                    val res = memoryManager.saveMemory(pending.key, pending.value, pending.category, encrypt = true)
                    res.fold(
                        onSuccess = {
                            CommandResponse("Saved securely to memory, boss.", "Saved memory: ${pending.key}", success = true)
                        },
                        onFailure = {
                            CommandResponse(it.message ?: "Could not save memory.", "Memory save blocked", success = false)
                        }
                    )
                } else {
                    CommandResponse("Okay, I will not save that information.", "Memory save declined", success = true)
                }
            }
        }
    }

    private fun matchCandidateByReply(
        candidates: List<Pair<String, String>>,
        raw: String,
        lower: String
    ): Pair<String, String>? {
        val indexWords = mapOf(
            "1" to 0, "one" to 0, "first" to 0,
            "2" to 1, "two" to 1, "second" to 1,
            "3" to 2, "three" to 2, "third" to 2
        )
        indexWords.forEach { (word, idx) ->
            if ((lower == word || lower.contains(word)) && idx < candidates.size) {
                return candidates[idx]
            }
        }
        return candidates.firstOrNull { (name, _) ->
            name.lowercase().contains(lower) || lower.contains(name.lowercase())
        }
    }

    private fun handleRememberCommand(raw: String, lower: String): CommandResponse {
        if (memoryManager.isSensitiveSecret(raw)) {
            return CommandResponse(
                "For your security, I never store passwords, PINs, OTPs, or API secrets in memory.",
                "Blocked secret storage",
                success = false
            )
        }
        if (lower.startsWith("my favourite song is ") || lower.startsWith("my favorite song is ")) {
            val song = raw.substringAfter(" is ", "").trim()
            if (song.isEmpty()) {
                return CommandResponse("Please tell me the song name to remember.", "Missing song name", success = false)
            }
            val res = memoryManager.saveMemory("favourite_song", song, MemoryCategory.FAVOURITE_SONG, encrypt = false)
            return res.fold(
                onSuccess = { CommandResponse("Got it, I'll remember your favourite song is $song.", "Saved favourite song") },
                onFailure = { CommandResponse(it.message ?: "Memory is disabled.", "Memory save failed", success = false) }
            )
        }

        val content = raw.replace(Regex("(?i)^(remember that|save that)\\s+"), "").trim()
        val isMatch = Regex("(?i)^(.+?)\\s+is\\s+(.+)$").find(content)
        val key = isMatch?.groupValues?.get(1)?.trim() ?: "note_${System.currentTimeMillis() % 10000}"
        val value = isMatch?.groupValues?.get(2)?.trim() ?: content

        val isPersonal = listOf("my name", "birthday", "address", "phone", "email", "wife", "husband", "friend")
            .any { lower.contains(it) }
        if (isPersonal) {
            memoryManager.shortTerm.pendingConfirmation =
                ShortTermMemoryManager.PendingConfirmation.SavePersonalMemory(
                    key = key,
                    value = value,
                    category = MemoryCategory.PERSONAL_FACT
                )
            return CommandResponse(
                "Should I save this personal memory encrypted on your device: $key is $value?",
                "Awaiting memory save consent",
                keepListeningForConfirmation = true
            )
        }

        val res = memoryManager.saveMemory(key, value, MemoryCategory.PREFERENCE, encrypt = false)
        return res.fold(
            onSuccess = { CommandResponse("I'll remember that: $content.", "Saved memory") },
            onFailure = { CommandResponse(it.message ?: "Memory is disabled.", "Memory save failed", success = false) }
        )
    }

    private fun handleForgetMemory(raw: String, lower: String): CommandResponse {
        val target = raw.replace(Regex("(?i)^(forget memory|forget that|delete memory)\\s+"), "").trim()
        if (target.isEmpty()) {
            return CommandResponse("Tell me which memory key you want me to forget.", "Missing memory key", success = false)
        }
        val deleted = memoryManager.deleteMemoryByKey(target)
        return if (deleted) {
            CommandResponse("I removed $target from memory.", "Deleted memory: $target", success = true)
        } else {
            val matches = memoryManager.searchMemories(target)
            if (matches.size == 1 && memoryManager.deleteMemory(matches.first().id)) {
                CommandResponse("I removed ${matches.first().key} from memory.", "Deleted memory", success = true)
            } else {
                CommandResponse("I couldn't find a saved memory matching $target.", "Memory not found", success = false)
            }
        }
    }

    private fun handleRecallMemory(lower: String): CommandResponse {
        if (lower.contains("favourite song") || lower.contains("favorite song")) {
            val song = memoryManager.getFavouriteSong()
            return if (song != null) {
                CommandResponse("Your favourite song is $song.", "Recalled favourite song")
            } else {
                CommandResponse("You haven't told me your favourite song yet.", "No favourite song", success = false)
            }
        }
        val topic = lower.substringAfter("about ", "").trim()
        val entries = if (topic.isNotEmpty()) {
            memoryManager.searchMemories(topic)
        } else {
            memoryManager.getAllMemories()
        }
        if (entries.isEmpty()) {
            return CommandResponse("I don't have any saved memories matching that yet.", "Memory empty", success = false)
        }
        val summary = entries.take(5).joinToString(". ") { "${it.key}: ${it.value}" }
        return CommandResponse("Here is what I remember: $summary.", "Recalled ${entries.size} memories")
    }

    private suspend fun handleWhatsAppCommand(raw: String, lower: String): CommandResponse {
        if (!whatsAppManager.hasContactsPermission()) {
            HandsFreeState.emitUiEvent(
                UiCommandEvent.RequestRuntimePermission(
                    Manifest.permission.READ_CONTACTS,
                    "Contacts permission is needed to find WhatsApp recipients."
                )
            )
            return CommandResponse(
                "I need Contacts permission to find your WhatsApp contact. Please grant the permission prompt.",
                "Contacts permission required",
                success = false
            )
        }

        if (lower.contains("call")) {
            val isVideo = lower.contains("video")
            val contactQuery = extractContactForCall(raw)
            if (contactQuery.isBlank()) {
                return CommandResponse("Who would you like to call on WhatsApp?", "Missing contact name", success = false)
            }
            val matches = whatsAppManager.findContactsByName(contactQuery)
            return when {
                matches.isEmpty() ->
                    CommandResponse("I couldn't find $contactQuery in your contacts.", "Contact not found", success = false)
                matches.size == 1 -> {
                    val c = matches.first()
                    memoryManager.shortTerm.lastContactName = c.displayName
                    val res = whatsAppManager.initiateWhatsAppCall(c.displayName, c.phoneNumber, isVideo)
                    CommandResponse(res.message, "WhatsApp ${if (isVideo) "video" else "voice"} call -> ${c.displayName}", success = res.success)
                }
                else -> {
                    val top = matches.take(3).map { it.displayName to it.phoneNumber }
                    val names = top.mapIndexed { i, p -> "${i + 1}: ${p.first}" }.joinToString(", ")
                    memoryManager.shortTerm.pendingConfirmation = ShortTermMemoryManager.PendingConfirmation.ChooseWhatsAppContact(
                        candidates = top,
                        message = null,
                        isCall = true,
                        isVideoCall = isVideo
                    )
                    CommandResponse(
                        "I found multiple contacts: $names. Which one should I call?",
                        "Multiple contacts found",
                        success = true,
                        keepListeningForConfirmation = true
                    )
                }
            }
        }

        val toIdx = lower.indexOf(" to ")
        val afterTarget = if (toIdx != -1) {
            raw.substring(toIdx + 4).trim()
        } else if (lower.startsWith("message ")) {
            raw.substring(8).trim()
        } else {
            ""
        }

        if (afterTarget.isNotEmpty()) {
            val sayingMatch = Regex("(?i)\\s+(saying|that|message)\\s+").find(afterTarget)
            val contactName: String
            val messageText: String?
            if (sayingMatch != null) {
                contactName = afterTarget.substring(0, sayingMatch.range.first).trim()
                messageText = afterTarget.substring(sayingMatch.range.last + 1).trim()
            } else {
                val parts = afterTarget.split(Regex("\\s+"), limit = 2)
                val fullMatches = whatsAppManager.findContactsByName(afterTarget)
                if (fullMatches.isNotEmpty() || parts.size == 1) {
                    contactName = afterTarget
                    messageText = null
                } else {
                    contactName = parts[0]
                    messageText = parts[1]
                }
            }

            val matches = whatsAppManager.findContactsByName(contactName)
            return when {
                matches.isEmpty() ->
                    CommandResponse("I couldn't find $contactName in your contacts.", "Contact not found", success = false)
                matches.size == 1 -> {
                    val c = matches.first()
                    memoryManager.shortTerm.lastContactName = c.displayName
                    if (messageText.isNullOrBlank()) {
                        val res = whatsAppManager.openChatWithMessage(c.displayName, c.phoneNumber, null)
                        CommandResponse(res.message, "Opened WhatsApp chat with ${c.displayName}", success = res.success)
                    } else {
                        askWhatsAppSendConfirmation(c.displayName, c.phoneNumber, messageText)
                    }
                }
                else -> {
                    val top = matches.take(3).map { it.displayName to it.phoneNumber }
                    val names = top.mapIndexed { i, p -> "${i + 1}: ${p.first}" }.joinToString(", ")
                    memoryManager.shortTerm.pendingConfirmation = ShortTermMemoryManager.PendingConfirmation.ChooseWhatsAppContact(
                        candidates = top,
                        message = messageText,
                        isCall = false,
                        isVideoCall = false
                    )
                    CommandResponse(
                        "I found multiple contacts: $names. Which one do you mean?",
                        "Multiple contacts found",
                        success = true,
                        keepListeningForConfirmation = true
                    )
                }
            }
        }

        if (lower.contains("share ")) {
            val text = raw.substringAfter("share ", "").replace("on whatsapp", "", ignoreCase = true).trim()
            val res = whatsAppManager.shareTextViaWhatsApp(text)
            return CommandResponse(res.message, "WhatsApp share", success = res.success)
        }

        val res = whatsAppManager.openWhatsAppApp()
        return CommandResponse(res.message, "Open WhatsApp", success = res.success)
    }

    private suspend fun askWhatsAppSendConfirmation(
        name: String,
        phone: String,
        message: String
    ): CommandResponse {
        if (!preferences.isWhatsAppConfirmRequired) {
            val res = whatsAppManager.openChatWithMessage(name, phone, message)
            return CommandResponse(res.message, "WhatsApp message -> $name", success = res.success)
        }
        memoryManager.shortTerm.pendingConfirmation = ShortTermMemoryManager.PendingConfirmation.SendWhatsAppMessage(
            contactName = name,
            phoneNumber = phone,
            message = message
        )
        return CommandResponse(
            spokenText = "I prepared a WhatsApp message to $name: \"$message\". Should I send this message?",
            actionSummary = "Prepared WhatsApp message to $name",
            success = true,
            keepListeningForConfirmation = true
        )
    }

    private fun extractContactForCall(raw: String): String {
        return raw.replace(Regex("(?i)(whatsapp|video|voice|audio|call|open|a|with|on|to)"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun isMediaControlCommand(lower: String): Boolean {
        return lower == "pause" || lower == "pause music" || lower == "pause youtube" || lower == "pause video" ||
            lower == "resume" || lower == "resume music" || lower == "resume youtube" || lower == "resume video" ||
            lower.contains("next song") || lower.contains("next track") || lower.contains("next video") || lower.contains("skip video") ||
            lower.contains("previous song") || lower.contains("previous track") || lower.contains("previous video") ||
            lower == "stop youtube" || lower == "stop music"
    }

    private fun handleMediaControl(lower: String): CommandResponse {
        val (keyCode, msg) = when {
            lower.contains("pause") -> KeyEvent.KEYCODE_MEDIA_PAUSE to "Paused media playback."
            lower.contains("resume") -> KeyEvent.KEYCODE_MEDIA_PLAY to "Resumed media playback."
            lower.contains("next") || lower.contains("skip") -> KeyEvent.KEYCODE_MEDIA_NEXT to "Skipped to next video or track."
            lower.contains("previous") -> KeyEvent.KEYCODE_MEDIA_PREVIOUS to "Returned to previous video or track."
            else -> KeyEvent.KEYCODE_MEDIA_STOP to "Stopped media playback."
        }
        val ok = youTubeManager.sendMediaControl(keyCode)
        return CommandResponse(
            spokenText = if (ok) msg else "Could not send media control.",
            actionSummary = msg,
            success = ok
        )
    }

    private fun isYouTubeOrPlayCommand(lower: String): Boolean {
        return lower.startsWith("play ") ||
            lower.contains("on youtube") ||
            (lower.contains("youtube") && (lower.contains("open") || lower.contains("search") || lower.contains("play"))) ||
            (lower.startsWith("search for ") && !lower.contains("google") && !lower.contains("web"))
    }

    private suspend fun handleYouTubeCommand(raw: String, lower: String): CommandResponse {
        if (lower.contains("play this youtube video") || lower == "play this video") {
            val selected = youTubeManager.selectedVideo
            return if (selected != null) {
                val opened = youTubeManager.openVideo(selected.videoId)
                CommandResponse(
                    if (opened) "Playing ${selected.title} on YouTube." else "Unable to launch YouTube for ${selected.title}.",
                    "Playing ${selected.title}",
                    success = opened
                )
            } else {
                CommandResponse("No YouTube video is currently selected.", "No selected video", success = false)
            }
        }

        if (lower.contains("favourite song") || lower.contains("favorite song")) {
            val fav = memoryManager.getFavouriteSong()
                ?: return CommandResponse(
                    "You haven't saved a favourite song yet. Say 'my favourite song is ...'",
                    "No favourite song",
                    success = false
                )
            return searchAndPlayYouTube(fav, autoPlay = true)
        }

        if (lower.contains("another one") || lower.contains("another song")) {
            val lastTopic = memoryManager.shortTerm.lastArtistOrTopic
            if (!lastTopic.isNullOrBlank()) {
                val results = youTubeManager.lastSearchResults
                val nextVid = if (results.size > 1) results[1] else null
                if (nextVid != null) {
                    youTubeManager.selectedVideo = nextVid
                    val ok = youTubeManager.openVideo(nextVid.videoId)
                    return CommandResponse("Playing another song: ${nextVid.title}.", "Playing ${nextVid.title}", success = ok)
                }
                return searchAndPlayYouTube("$lastTopic song", autoPlay = true)
            }
        }

        var query = raw.trim()
            .replace(Regex("(?i)^(hey|ok|okay)\\s+(kall|call|karl|kal|carl|kaal|kell)[,!.;:\\s]*"), "")
            .replace(Regex("(?i)^(open|opening|launch|launching|go\\s+to|start)\\s+(the\\s+)?youtube(\\s+app)?(\\s*(,|and|to|then)\\s*)?"), "")
            .replace(Regex("(?i)^(search|searching|find|finding|look\\s+up)\\s+((on|in)\\s+youtube\\s+)?(for|about)?\\s*"), "")
            .replace(Regex("(?i)^youtube\\s+(search\\s+for|search|play)\\s+"), "")
            .replace(Regex("(?i)^(play|playing)\\s+"), "")
            .replace(Regex("(?i)\\s+(on|in|from)\\s+(the\\s+)?youtube\\s*$"), "")
            .replace(Regex("(?i)^youtube\\s*$"), "")
            .trim()

        query = query
            .replace(Regex("(?i)^(search\\s+for|search|play)\\s+"), "")
            .replace(Regex("(?i)\\s+(on|in)\\s+youtube\\s*$"), "")
            .trim()

        if (query.isBlank() || query.equals("youtube", ignoreCase = true)) {
            val res = deviceControl.launchAppByName("youtube")
            return CommandResponse(res.message, "Open YouTube", success = res.success)
        }

        val isExplicitSearch = lower.contains("search ") && !lower.contains("play ")
        return searchAndPlayYouTube(query, autoPlay = !isExplicitSearch)
    }

    private suspend fun searchAndPlayYouTube(query: String, autoPlay: Boolean): CommandResponse {
        memoryManager.shortTerm.lastYouTubeQuery = query
        memoryManager.shortTerm.lastArtistOrTopic = query
        memoryManager.recordUsageIfConsented(
            "recent_youtube_topic",
            query,
            MemoryCategory.FREQUENT_COMMAND
        )
        val result = youTubeManager.searchVideos(query)
        return result.fold(
            onSuccess = { videos ->
                if (videos.isEmpty()) {
                    CommandResponse("I couldn't find YouTube results for $query.", "No YouTube results", success = false)
                } else if (autoPlay) {
                    val top = videos.first()
                    youTubeManager.selectedVideo = top
                    memoryManager.shortTerm.lastSelectedVideoId = top.videoId
                    memoryManager.shortTerm.lastSelectedVideoTitle = top.title
                    val opened = youTubeManager.openVideo(top.videoId)
                    if (opened) {
                        CommandResponse("Playing ${top.title} on YouTube.", "Playing ${top.title}", success = true)
                    } else {
                        CommandResponse("Found ${top.title}, but couldn't launch YouTube.", "Launch failed", success = false)
                    }
                } else {
                    HandsFreeState.emitUiEvent(UiCommandEvent.ShowYouTubeResults(query))
                    CommandResponse(
                        "I found ${videos.size} YouTube results for $query. Showing them on screen.",
                        "YouTube search: $query",
                        success = true
                    )
                }
            },
            onFailure = { err ->
                val msg = err.message ?: "YouTube search failed."
                if (msg.contains("not configured", ignoreCase = true)) {
                    val ok = youTubeManager.openYouTubeSearchFallback(query)
                    CommandResponse(
                        "YouTube API key is not configured in Settings, so I opened YouTube search for $query.",
                        "Opened YouTube search fallback",
                        success = ok
                    )
                } else {
                    CommandResponse(msg, "YouTube API error", success = false)
                }
            }
        )
    }

    private suspend fun tryDeviceControl(raw: String, lower: String): CommandResponse? {
        // Volume
        if (lower.contains("volume") || lower.contains("louder") || lower.contains("quieter") || lower == "mute" || lower == "unmute") {
            val stream = when {
                lower.contains("ring") -> AudioManager.STREAM_RING
                lower.contains("alarm") -> AudioManager.STREAM_ALARM
                else -> AudioManager.STREAM_MUSIC
            }
            val pct = extractPercentage(lower)
            val res = when {
                pct != null -> deviceControl.setVolumePercent(pct, stream)
                lower.contains("unmute") -> deviceControl.muteVolume(false, stream)
                lower.contains("mute") -> deviceControl.muteVolume(true, stream)
                lower.contains("decrease") || lower.contains("lower") || lower.contains("down") || lower.contains("quieter") ->
                    deviceControl.decreaseVolume(stream)
                else -> deviceControl.increaseVolume(stream)
            }
            return CommandResponse(res.message, "Volume control", success = res.success)
        }

        // Brightness
        if (lower.contains("brightness")) {
            val pct = extractPercentage(lower)
            val res = when {
                lower.contains("auto") -> deviceControl.setAutoBrightness(!lower.contains("off") && !lower.contains("disable"))
                pct != null -> deviceControl.setBrightnessPercent(pct)
                lower.contains("full") || lower.contains("max") -> deviceControl.setBrightnessPercent(100)
                lower.contains("min") || lower.contains("low") -> deviceControl.setBrightnessPercent(15)
                lower.contains("decrease") || lower.contains("lower") || lower.contains("dim") || lower.contains("down") ->
                    deviceControl.adjustBrightness(false)
                else -> deviceControl.adjustBrightness(true)
            }
            return CommandResponse(res.message, "Brightness control", success = res.success)
        }

        // Flashlight
        if (lower.contains("flashlight") || lower.contains("torch")) {
            val res = when {
                lower.contains("toggle") -> deviceControl.toggleFlashlight()
                lower.contains("off") -> deviceControl.setFlashlight(false)
                else -> deviceControl.setFlashlight(true)
            }
            return CommandResponse(res.message, "Flashlight control", success = res.success)
        }

        // Bluetooth
        if (lower.contains("bluetooth")) {
            if (lower.contains("status") || lower.contains("is bluetooth")) {
                return CommandResponse(deviceControl.getBluetoothStatus(), "Checked Bluetooth status", success = true)
            }
            if (lower.contains("setting")) {
                val res = deviceControl.openSettingsScreen(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth settings")
                return CommandResponse(res.message, "Bluetooth settings", success = res.success)
            }
            val acc = KallAccessibilityService.instance
            if (acc != null && acc.toggleQuickSetting("Bluetooth")) {
                return CommandResponse("Toggled Bluetooth.", "Toggled Bluetooth", success = true)
            }
            val action = if (lower.contains("off") || lower.contains("disable")) "turn off" else "turn on"
            val res = deviceControl.openBluetoothSettings(action)
            return CommandResponse(res.message, "Bluetooth settings", success = res.success)
        }

        // Wi-Fi & Mobile Data
        if (lower.contains("wi-fi") || lower.contains("wifi")) {
            if (lower.contains("status") || lower.contains("check")) {
                return CommandResponse(deviceControl.getNetworkStatus(), "Checked Wi-Fi status", success = true)
            }
            if (lower.contains("setting")) {
                val res = deviceControl.openWifiPanel()
                return CommandResponse(res.message, "Wi-Fi settings", success = res.success)
            }
            val acc = KallAccessibilityService.instance
            if (acc != null && acc.toggleQuickSetting("Wi-Fi", "WiFi", "Internet")) {
                return CommandResponse("Toggled Wi-Fi.", "Toggled Wi-Fi", success = true)
            }
            val res = deviceControl.openWifiPanel()
            return CommandResponse(res.message, "Wi-Fi panel", success = res.success)
        }
        if (lower.contains("mobile data") || lower.contains("data on") || lower.contains("data off") || lower.contains("cellular")) {
            if (lower.contains("status") || lower.contains("check")) {
                return CommandResponse(deviceControl.getNetworkStatus(), "Checked mobile data status", success = true)
            }
            if (lower.contains("setting")) {
                val res = deviceControl.openMobileDataPanel()
                return CommandResponse(res.message, "Mobile data settings", success = res.success)
            }
            val acc = KallAccessibilityService.instance
            if (acc != null && acc.toggleQuickSetting("Mobile data", "Cellular data", "Internet")) {
                return CommandResponse("Toggled Mobile Data.", "Toggled Mobile Data", success = true)
            }
            val res = deviceControl.openMobileDataPanel()
            return CommandResponse(res.message, "Mobile data panel", success = res.success)
        }

        // Airplane mode
        if (lower.contains("airplane mode") || lower.contains("flight mode")) {
            if (lower.contains("setting")) {
                val res = deviceControl.openAirplaneModeSettings()
                return CommandResponse(res.message, "Airplane mode settings", success = res.success)
            }
            val acc = KallAccessibilityService.instance
            if (acc != null && acc.toggleQuickSetting("Airplane mode", "Flight mode")) {
                return CommandResponse("Toggled Airplane mode.", "Toggled Airplane mode", success = true)
            }
            val res = deviceControl.openAirplaneModeSettings()
            return CommandResponse(res.message, "Airplane mode settings", success = res.success)
        }

        // Lock phone
        if (lower.contains("lock my phone") ||
            lower.contains("lock the phone") ||
            lower.contains("lock phone") ||
            lower.contains("lock screen") ||
            lower.contains("lock the screen") ||
            lower.contains("lock device") ||
            lower.contains("turn off screen")
        ) {
            val res = deviceControl.lockScreen()
            return CommandResponse(res.message, "Screen lock", success = res.success)
        }

        // Auto-rotate
        if (lower.contains("auto rotate") || lower.contains("auto-rotate")) {
            val enable = !lower.contains("off") && !lower.contains("disable")
            val res = deviceControl.setAutoRotate(enable)
            return CommandResponse(res.message, "Auto-rotate", success = res.success)
        }

        // Do Not Disturb
        if (lower.contains("do not disturb") || lower.contains("dnd")) {
            val enable = !lower.contains("off") && !lower.contains("disable")
            val res = deviceControl.setDoNotDisturb(enable)
            return CommandResponse(res.message, "Do Not Disturb", success = res.success)
        }

        // Battery & Device info
        if (lower.contains("battery saver")) {
            val res = deviceControl.openBatterySaverSettings()
            return CommandResponse(res.message, "Battery saver", success = res.success)
        }
        if (lower.contains("battery") || lower.contains("charging")) {
            val res = deviceControl.getBatteryInfo()
            return CommandResponse(res.message, "Battery info", success = res.success)
        }
        if (lower.contains("device info") || lower.contains("phone info")) {
            val res = deviceControl.getDeviceInfo()
            return CommandResponse(res.message, "Device info", success = res.success)
        }

        // Settings screens & Camera & App Launch
        if (lower.contains("location settings")) {
            val res = deviceControl.openSettingsScreen(Settings.ACTION_LOCATION_SOURCE_SETTINGS, "Location settings")
            return CommandResponse(res.message, "Location settings", success = res.success)
        }
        if (lower.contains("notification settings")) {
            val res = deviceControl.openSettingsScreen(Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS, "Notification settings")
            return CommandResponse(res.message, "Notification settings", success = res.success)
        }
        if (lower.contains("display settings") || lower.contains("screen settings")) {
            val res = deviceControl.openSettingsScreen(Settings.ACTION_DISPLAY_SETTINGS, "Display settings")
            return CommandResponse(res.message, "Display settings", success = res.success)
        }
        if (lower.contains("sound settings") || lower.contains("volume settings")) {
            val res = deviceControl.openSettingsScreen(Settings.ACTION_SOUND_SETTINGS, "Sound settings")
            return CommandResponse(res.message, "Sound settings", success = res.success)
        }
        if (lower.contains("app settings")) {
            val res = deviceControl.openAppDetailsSettings()
            return CommandResponse(res.message, "App settings", success = res.success)
        }
        if (lower.contains("phone settings") || lower == "open settings" || lower == "settings" ||
            lower.contains("open android settings") || lower.contains("open setting")
        ) {
            val res = deviceControl.openSettingsScreen(Settings.ACTION_SETTINGS, "Android settings")
            return CommandResponse(res.message, "Android settings", success = res.success)
        }
        if (lower.contains("open camera") || lower == "camera") {
            val res = deviceControl.openCamera()
            if (res.requiresPermission != null) {
                HandsFreeState.emitUiEvent(
                    UiCommandEvent.RequestRuntimePermission(
                        res.requiresPermission,
                        "Camera permission is required to open the camera."
                    )
                )
            }
            return CommandResponse(res.message, "Camera", success = res.success)
        }
        if (lower.startsWith("open ") || lower.startsWith("launch ") || lower.startsWith("find app ")) {
            val appName = raw.replace(Regex("(?i)^(open|launch|find app)\\s+"), "").trim()
            if (appName.isNotEmpty()) {
                val res = deviceControl.launchAppByName(appName)
                return CommandResponse(res.message, "Launch app: $appName", success = res.success)
            }
        }
        return null
    }

    private suspend fun tryUiAndBrowserCommand(raw: String, lower: String): CommandResponse? {
        val acc = KallAccessibilityService.instance

        val urlMatch = Regex("(?i)\\b([a-z0-9-]+\\.(com|org|net|io|in|co|ai|edu|gov|tv|me|dev)(/\\S*)?)\\b").find(raw)
        if (lower.contains("open browser") || lower.contains("open website") || lower.contains("open site") ||
            (urlMatch != null && (lower.startsWith("open ") || lower.startsWith("go to ") || lower.contains("browser")))
        ) {
            val siteToken = urlMatch?.value ?: raw
                .replace(Regex("(?i)^(open\\s+browser\\s*(and\\s*(open|go\\s+to))?|open\\s+website|open\\s+site|go\\s+to)\\s*"), "")
                .trim()
            if (siteToken.isBlank() || siteToken.equals("browser", ignoreCase = true)) {
                val res = deviceControl.launchAppByName("chrome")
                return CommandResponse(res.message, "Open browser", success = res.success)
            }
            val url = if (siteToken.startsWith("http://") || siteToken.startsWith("https://")) {
                siteToken
            } else if (siteToken.contains(".")) {
                "https://$siteToken"
            } else {
                "https://www.${siteToken.replace(" ", "")}.com"
            }
            return try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
                CommandResponse("Opening $siteToken in your browser.", "Opened $url", success = true)
            } catch (_: Exception) {
                CommandResponse("Could not open $siteToken in browser.", "Browser launch failed", success = false)
            }
        }

        if (lower.contains("subscribe")) {
            if (acc == null) {
                return CommandResponse(
                    "Please enable KALL Screen & Touch Control in KALL Permission Center so I can tap Subscribe.",
                    "Accessibility required",
                    success = false
                )
            }
            val clicked = acc.clickNodeByText("Subscribe")
            return if (clicked) {
                CommandResponse("Tapped Subscribe for you.", "Tapped Subscribe", success = true)
            } else {
                CommandResponse("I couldn't find an active Subscribe button on the current screen.", "Subscribe button not found", success = false)
            }
        }

        if (lower.contains("read screen") || lower.contains("what's on my screen") || lower.contains("what is on the screen")) {
            if (acc == null) {
                return CommandResponse(
                    "Enable KALL Screen & Touch Control in Permission Center to read the screen.",
                    "Accessibility required",
                    success = false
                )
            }
            val content = acc.readScreenText()
            return if (content.isBlank()) {
                CommandResponse("I couldn't read any text on the current screen.", "Screen empty", success = false)
            } else {
                CommandResponse("On screen I see: $content", "Read screen content", success = true)
            }
        }

        if (lower.startsWith("tap ") || lower.startsWith("click ")) {
            val target = raw.replace(Regex("(?i)^(tap|click)(\\s+on)?\\s+"), "").trim()
            if (target.isNotEmpty()) {
                if (acc == null) {
                    return CommandResponse(
                        "Enable KALL Screen & Touch Control in Permission Center so I can tap $target.",
                        "Accessibility required",
                        success = false
                    )
                }
                val ok = acc.clickNodeByText(target)
                return if (ok) {
                    CommandResponse("Tapped $target.", "Tapped $target", success = true)
                } else {
                    CommandResponse("I couldn't find $target on the screen.", "Element not found: $target", success = false)
                }
            }
        }

        if (lower == "scroll down" || lower == "swipe down") {
            return if (acc?.scrollScreen(forward = true) == true) {
                CommandResponse("Scrolling down.", "Scrolled down", success = true)
            } else {
                CommandResponse("Enable KALL Screen & Touch Control in Permission Center to scroll.", "Scroll unavailable", success = false)
            }
        }
        if (lower == "scroll up" || lower == "swipe up") {
            return if (acc?.scrollScreen(forward = false) == true) {
                CommandResponse("Scrolling up.", "Scrolled up", success = true)
            } else {
                CommandResponse("Enable KALL Screen & Touch Control in Permission Center to scroll.", "Scroll unavailable", success = false)
            }
        }
        if (lower.startsWith("type ")) {
            val textToType = raw.substring(5).trim()
            return if (acc?.typeTextIntoFocusedOrSearch(textToType) == true) {
                CommandResponse("Typed $textToType.", "Typed text", success = true)
            } else {
                CommandResponse("No editable text box found or Accessibility is not enabled.", "Type failed", success = false)
            }
        }
        if (lower == "go back" || lower == "back") {
            return if (acc?.performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) == true) {
                CommandResponse("Going back.", "Back", success = true)
            } else null
        }
        if (lower == "go home" || lower == "home screen") {
            return if (acc?.performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME) == true) {
                CommandResponse("Going to home screen.", "Home", success = true)
            } else null
        }
        if (lower == "open recents" || lower == "recent apps") {
            return if (acc?.performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS) == true) {
                CommandResponse("Opening recent apps.", "Recents", success = true)
            } else null
        }
        if (lower == "open quick settings" || lower == "quick settings") {
            return if (acc?.performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS) == true) {
                CommandResponse("Opening quick settings.", "Quick Settings", success = true)
            } else null
        }
        return null
    }

    private fun tryAdditionalFeature(raw: String, lower: String): CommandResponse? {
        if (lower.contains("what time") || lower == "time" || lower.contains("current time")) {
            val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
            return CommandResponse("The current time is $timeStr.", "Told current time")
        }
        if (lower.contains("what date") || lower.contains("today's date") || lower == "date") {
            val dateStr = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault()).format(Date())
            return CommandResponse("Today is $dateStr.", "Told current date")
        }
        if (lower.contains("set a timer") || lower.contains("set timer")) {
            val seconds = extractTimerSeconds(lower) ?: 60
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return try {
                context.startActivity(intent)
                CommandResponse("Setting a timer for $seconds seconds.", "Timer set")
            } catch (_: Exception) {
                CommandResponse("No clock app available to set a timer.", "Timer failed", success = false)
            }
        }
        if (lower.contains("set an alarm") || lower.contains("set alarm")) {
            val (hour, min) = extractAlarmTime(lower) ?: (7 to 0)
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, min)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return try {
                context.startActivity(intent)
                CommandResponse(String.format(Locale.getDefault(), "Opening alarm for %02d:%02d.", hour, min), "Alarm setup")
            } catch (_: Exception) {
                CommandResponse("No clock app available to set an alarm.", "Alarm failed", success = false)
            }
        }
        if (lower.contains("read notification") || lower.contains("read my notification")) {
            if (!KallNotificationListenerService.isPermissionGranted(context)) {
                val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(intent) }
                return CommandResponse(
                    "Notification access permission is required to read your notifications. I've opened Notification Access settings.",
                    "Notification permission required",
                    success = false
                )
            }
            val list = KallNotificationListenerService.instance?.getReadableNotifications(5).orEmpty()
            return if (list.isEmpty()) {
                CommandResponse("You have no active notifications.", "No notifications")
            } else {
                CommandResponse("Your recent notifications are: ${list.joinToString(". ")}.", "Read ${list.size} notifications")
            }
        }
        if (lower.startsWith("search the web") || lower.startsWith("google ") || lower.startsWith("search google")) {
            val q = raw.replace(Regex("(?i)^(search the web for|search the web|search google for|google)\\s*"), "").trim()
            if (q.isNotEmpty()) {
                val url = "https://www.google.com/search?q=" + URLEncoder.encode(q, "UTF-8")
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                return CommandResponse("Searching the web for $q.", "Web search: $q")
            }
        }
        return null
    }

    private fun extractPercentage(lower: String): Int? {
        val m = Regex("(\\d{1,3})\\s*(%|percent)?").find(lower) ?: return null
        val v = m.groupValues[1].toIntOrNull() ?: return null
        return if (v in 0..100) v else null
    }

    private fun extractTimerSeconds(lower: String): Int? {
        val m = Regex("(\\d+)\\s*(second|seconds|sec|minute|minutes|min|hour|hours|hr)").find(lower) ?: return null
        val n = m.groupValues[1].toIntOrNull() ?: return null
        return when {
            m.groupValues[2].startsWith("min") -> n * 60
            m.groupValues[2].startsWith("h") -> n * 3600
            else -> n
        }
    }

    private fun extractAlarmTime(lower: String): Pair<Int, Int>? {
        val m = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?").find(lower) ?: return null
        var h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val ampm = m.groupValues[3]
        if (ampm == "pm" && h < 12) h += 12
        if (ampm == "am" && h == 12) h = 0
        return h.coerceIn(0, 23) to min.coerceIn(0, 59)
    }

    companion object {
        private val WAKE_PREFIXES = listOf(
            "hey kall", "hey call", "hey karl", "hey kal", "hey carl",
            "hey kaal", "hey kell", "a kall", "ok kall", "okay kall"
        )

        fun containsWakeWord(text: String): Boolean {
            val lower = text.lowercase(Locale.getDefault())
            return WAKE_PREFIXES.any { lower.contains(it) }
        }

        fun stripWakeWordPrefix(text: String): String {
            var result = text.trim()
            val lower = result.lowercase(Locale.getDefault())
            for (prefix in WAKE_PREFIXES) {
                val idx = lower.indexOf(prefix)
                if (idx != -1) {
                    result = result.substring(idx + prefix.length).trimStart(',', '.', ' ', ':', ';', '!')
                    break
                }
            }
            return result.trim()
        }
    }
}
