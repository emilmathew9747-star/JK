package com.jarvis.assistant.data.preferences

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.jarvis.assistant.data.model.ChatTurn
import com.jarvis.assistant.data.model.GeminiConstants
import com.jarvis.assistant.security.CryptoHelper

class AppPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    companion object {
        private const val PREF_NAME = "jarvis_prefs"
        private const val KEY_API_KEY = "key_api_key"
        private const val KEY_YOUTUBE_API_KEY_ENC = "key_youtube_api_key_enc"
        private const val KEY_AI_PROVIDER = "key_ai_provider"
        private const val KEY_GROK_API_KEY_ENC = "key_grok_api_key_enc"
        private const val KEY_GROK_MODEL = "key_grok_model"
        private const val KEY_GROK_VOICE = "key_grok_voice"
        private const val KEY_MODEL = "key_model"
        private const val KEY_VOICE = "key_voice"
        private const val KEY_PERSONALITY = "key_personality"
        private const val KEY_USER_NAME = "key_user_name"
        private const val KEY_MIC_MUTED = "key_mic_muted"
        private const val KEY_CHAT_HISTORY = "key_chat_history"

        // LiveKit Backend configuration
        private const val KEY_BACKEND_URL = "key_backend_url"
        private const val KEY_BACKEND_AUTH_TOKEN_ENC = "key_backend_auth_token_enc"
        private const val KEY_LIVEKIT_ROOM = "key_livekit_room"
        private const val KEY_LIVEKIT_MODEL = "key_livekit_model"
        private const val KEY_LIVEKIT_VOICE = "key_livekit_voice"

        // Hands-free & voice
        private const val KEY_HANDS_FREE_ENABLED = "key_hands_free_enabled"
        private const val KEY_WAKE_WORD_SENSITIVITY = "key_wake_word_sensitivity"
        private const val KEY_CONTINUOUS_MODE = "key_continuous_mode"
        private const val KEY_TTS_SPEECH_RATE = "key_tts_speech_rate"
        private const val KEY_TTS_PITCH = "key_tts_pitch"
        private const val KEY_START_ON_BOOT = "key_start_on_boot"

        // Memory & privacy
        private const val KEY_MEMORY_ENABLED = "key_memory_enabled"
        private const val KEY_AUTO_LEARN_CONSENT = "key_auto_learn_consent"
        private const val KEY_WHATSAPP_CONFIRM = "key_whatsapp_confirm"
    }

    var backendBaseUrl: String
        get() = (prefs.getString(KEY_BACKEND_URL, "") ?: "").trim().trimEnd('/')
        set(value) = prefs.edit().putString(KEY_BACKEND_URL, value.trim().trimEnd('/')).apply()

    var backendAuthToken: String
        get() {
            val enc = prefs.getString(KEY_BACKEND_AUTH_TOKEN_ENC, "") ?: ""
            return if (enc.isBlank()) "" else CryptoHelper.decrypt(enc)
        }
        set(value) {
            val trimmed = value.trim()
            if (trimmed.isEmpty()) {
                prefs.edit().remove(KEY_BACKEND_AUTH_TOKEN_ENC).apply()
            } else {
                prefs.edit().putString(KEY_BACKEND_AUTH_TOKEN_ENC, CryptoHelper.encrypt(trimmed)).apply()
            }
        }

    var liveKitRoomName: String
        get() {
            val stored = (prefs.getString(KEY_LIVEKIT_ROOM, GeminiConstants.DEFAULT_ROOM_NAME)
                ?: GeminiConstants.DEFAULT_ROOM_NAME).trim()
            return stored.ifEmpty { GeminiConstants.DEFAULT_ROOM_NAME }
        }
        set(value) {
            val sanitized = value.trim().replace(Regex("[^a-zA-Z0-9_-]"), "-")
            prefs.edit().putString(
                KEY_LIVEKIT_ROOM,
                if (sanitized.length >= 3) sanitized.take(64) else GeminiConstants.DEFAULT_ROOM_NAME
            ).apply()
        }

    var liveKitModel: String
        get() {
            val stored = prefs.getString(KEY_LIVEKIT_MODEL, GeminiConstants.LIVEKIT_DEFAULT_MODEL)
                ?: GeminiConstants.LIVEKIT_DEFAULT_MODEL
            return if (GeminiConstants.LIVEKIT_SUPPORTED_MODELS.contains(stored)) {
                stored
            } else {
                GeminiConstants.LIVEKIT_DEFAULT_MODEL
            }
        }
        set(value) = prefs.edit().putString(KEY_LIVEKIT_MODEL, value.trim()).apply()

    var liveKitVoice: String
        get() {
            val stored = prefs.getString(KEY_LIVEKIT_VOICE, "Aoede") ?: "Aoede"
            return if (GeminiConstants.SUPPORTED_VOICES.contains(stored)) stored else "Aoede"
        }
        set(value) = prefs.edit().putString(KEY_LIVEKIT_VOICE, value.trim()).apply()

    var apiKey: String
        get() = prefs.getString(KEY_API_KEY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_API_KEY, value.trim()).apply()

    var aiProvider: String
        get() = prefs.getString(KEY_AI_PROVIDER, GeminiConstants.PROVIDER_LIVEKIT)
            ?: GeminiConstants.PROVIDER_LIVEKIT
        set(value) = prefs.edit().putString(KEY_AI_PROVIDER, value).apply()

    var grokApiKey: String
        get() {
            val enc = prefs.getString(KEY_GROK_API_KEY_ENC, "") ?: ""
            return if (enc.isBlank()) "" else CryptoHelper.decrypt(enc)
        }
        set(value) {
            val trimmed = value.trim()
            if (trimmed.isEmpty()) {
                prefs.edit().remove(KEY_GROK_API_KEY_ENC).apply()
            } else {
                prefs.edit().putString(KEY_GROK_API_KEY_ENC, CryptoHelper.encrypt(trimmed)).apply()
            }
        }

    var grokModel: String
        get() {
            val stored = prefs.getString(KEY_GROK_MODEL, GeminiConstants.GROK_DEFAULT_MODEL)
                ?: GeminiConstants.GROK_DEFAULT_MODEL
            return if (GeminiConstants.GROK_SUPPORTED_MODELS.contains(stored)) stored else GeminiConstants.GROK_DEFAULT_MODEL
        }
        set(value) = prefs.edit().putString(KEY_GROK_MODEL, value).apply()

    var grokVoice: String
        get() {
            val stored = prefs.getString(KEY_GROK_VOICE, "Ara") ?: "Ara"
            return if (GeminiConstants.GROK_SUPPORTED_VOICES.contains(stored)) stored else "Ara"
        }
        set(value) = prefs.edit().putString(KEY_GROK_VOICE, value).apply()

    var youtubeApiKey: String
        get() {
            val enc = prefs.getString(KEY_YOUTUBE_API_KEY_ENC, "") ?: ""
            return if (enc.isBlank()) "" else CryptoHelper.decrypt(enc)
        }
        set(value) {
            val trimmed = value.trim()
            if (trimmed.isEmpty()) {
                prefs.edit().remove(KEY_YOUTUBE_API_KEY_ENC).apply()
            } else {
                prefs.edit().putString(KEY_YOUTUBE_API_KEY_ENC, CryptoHelper.encrypt(trimmed)).apply()
            }
        }

    var aiModel: String
        get() {
            val stored = prefs.getString(KEY_MODEL, GeminiConstants.DEFAULT_MODEL) ?: GeminiConstants.DEFAULT_MODEL
            return if (GeminiConstants.SUPPORTED_MODELS.contains(stored)) stored else GeminiConstants.DEFAULT_MODEL
        }
        set(value) = prefs.edit().putString(KEY_MODEL, value).apply()

    var voice: String
        get() = prefs.getString(KEY_VOICE, "Aoede") ?: "Aoede"
        set(value) = prefs.edit().putString(KEY_VOICE, value).apply()

    var personality: String
        get() = prefs.getString(KEY_PERSONALITY, GeminiConstants.PERSONALITY_ASSISTANT)
            ?: GeminiConstants.PERSONALITY_ASSISTANT
        set(value) = prefs.edit().putString(KEY_PERSONALITY, value).apply()

    var userName: String
        get() = prefs.getString(KEY_USER_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_USER_NAME, value.trim()).apply()

    var isMicMuted: Boolean
        get() = prefs.getBoolean(KEY_MIC_MUTED, false)
        set(value) = prefs.edit().putBoolean(KEY_MIC_MUTED, value).apply()

    var isHandsFreeEnabled: Boolean
        get() = prefs.getBoolean(KEY_HANDS_FREE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_HANDS_FREE_ENABLED, value).apply()

    var wakeWordSensitivity: Float
        get() = prefs.getFloat(KEY_WAKE_WORD_SENSITIVITY, 0.65f)
        set(value) = prefs.edit().putFloat(KEY_WAKE_WORD_SENSITIVITY, value.coerceIn(0.1f, 1.0f)).apply()

    var isContinuousMode: Boolean
        get() = prefs.getBoolean(KEY_CONTINUOUS_MODE, true)
        set(value) = prefs.edit().putBoolean(KEY_CONTINUOUS_MODE, value).apply()

    var ttsSpeechRate: Float
        get() = prefs.getFloat(KEY_TTS_SPEECH_RATE, 1.15f)
        set(value) = prefs.edit().putFloat(KEY_TTS_SPEECH_RATE, value.coerceIn(0.6f, 1.8f)).apply()

    var ttsPitch: Float
        get() = prefs.getFloat(KEY_TTS_PITCH, 1.0f)
        set(value) = prefs.edit().putFloat(KEY_TTS_PITCH, value.coerceIn(0.6f, 1.6f)).apply()

    var isStartOnBoot: Boolean
        get() = prefs.getBoolean(KEY_START_ON_BOOT, false)
        set(value) = prefs.edit().putBoolean(KEY_START_ON_BOOT, value).apply()

    var isMemoryEnabled: Boolean
        get() = prefs.getBoolean(KEY_MEMORY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_MEMORY_ENABLED, value).apply()

    var isAutoLearnConsent: Boolean
        get() = prefs.getBoolean(KEY_AUTO_LEARN_CONSENT, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_LEARN_CONSENT, value).apply()

    var isWhatsAppConfirmRequired: Boolean
        get() = prefs.getBoolean(KEY_WHATSAPP_CONFIRM, true)
        set(value) = prefs.edit().putBoolean(KEY_WHATSAPP_CONFIRM, value).apply()

    fun loadChatHistory(): List<ChatTurn> {
        val json = prefs.getString(KEY_CHAT_HISTORY, null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<ChatTurn>>() {}.type
            gson.fromJson<List<ChatTurn>>(json, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveChatHistory(history: List<ChatTurn>) {
        prefs.edit().putString(KEY_CHAT_HISTORY, gson.toJson(history)).apply()
    }

    fun clearChatHistory() {
        prefs.edit().remove(KEY_CHAT_HISTORY).apply()
    }
}
