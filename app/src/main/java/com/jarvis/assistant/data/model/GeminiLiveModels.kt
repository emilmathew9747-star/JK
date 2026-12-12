package com.jarvis.assistant.data.model

import com.google.gson.annotations.SerializedName

object GeminiConstants {
    const val PROVIDER_LIVEKIT = "LIVEKIT"
    const val PROVIDER_GEMINI = "GEMINI"
    const val PROVIDER_GROK = "GROK"

    // Confirmed Gemini Live speech-to-speech model ID for LiveKit Agent.
    // Note: gemini-3.5-flash is NOT a Live speech-to-speech model.
    // Preferred Live model: gemini-3.1-flash-live-preview
    // Supported alternatives: gemini-2.5-flash-native-audio-preview-12-2025, google/gemini-3.8-live (Inference)
    const val LIVEKIT_DEFAULT_MODEL = "gemini-3.1-flash-live-preview"
    val LIVEKIT_SUPPORTED_MODELS = listOf(
        "gemini-3.1-flash-live-preview",
        "gemini-2.5-flash-native-audio-preview-12-2025",
        "google/gemini-3.8-live"
    )
    const val DEFAULT_ROOM_NAME = "kall-room-default"

    const val DEFAULT_MODEL = "models/gemini-2.5-flash-native-audio-preview-12-2025"
    val SUPPORTED_MODELS = listOf(
        "models/gemini-2.5-flash-native-audio-preview-12-2025",
        "models/gemini-2.5-flash-native-audio-preview-09-2025"
    )
    val SUPPORTED_VOICES = listOf(
        "Aoede", "Charon", "Kore", "Fenrir", "Puck", "Leda", "Orus", "Zephyr"
    )

    const val GROK_DEFAULT_MODEL = "grok-3-mini-fast"
    val GROK_SUPPORTED_MODELS = listOf(
        "grok-3-mini-fast",
        "grok-3-fast",
        "grok-2-latest"
    )
    val GROK_SUPPORTED_VOICES = listOf(
        "Ara", "Rex", "Sal", "Eve", "Leo"
    )
    const val GROK_WS_URL = "wss://api.x.ai/v1/realtime"

    const val PERSONALITY_GIRLFRIEND = "Girlfriend Mode"
    const val PERSONALITY_PROFESSIONAL = "Professional Mode"
    const val PERSONALITY_ASSISTANT = "Assistant Mode"

    val SUPPORTED_PERSONALITIES = listOf(
        PERSONALITY_ASSISTANT,
        PERSONALITY_GIRLFRIEND,
        PERSONALITY_PROFESSIONAL
    )

    const val WS_BASE_URL =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val KEEPALIVE_INTERVAL_SEC = 8L
    const val SESSION_RENEWAL_MS = 9 * 60 * 1000L
}

// Request Models
data class GeminiBidiSetup(
    @SerializedName("setup") val setup: SetupPayload
)

data class SetupPayload(
    @SerializedName("model") val model: String,
    @SerializedName("generationConfig") val generationConfig: GenerationConfigPayload,
    @SerializedName("systemInstruction") val systemInstruction: ContentPayload? = null,
    @SerializedName("tools") val tools: List<ToolPayload>? = null
)

data class ToolPayload(
    @SerializedName("functionDeclarations") val functionDeclarations: List<FunctionDeclarationPayload>
)

data class FunctionDeclarationPayload(
    @SerializedName("name") val name: String,
    @SerializedName("description") val description: String,
    @SerializedName("parameters") val parameters: FunctionParametersPayload
)

data class FunctionParametersPayload(
    @SerializedName("type") val type: String = "OBJECT",
    @SerializedName("properties") val properties: Map<String, PropertySchemaPayload>,
    @SerializedName("required") val required: List<String>
)

data class PropertySchemaPayload(
    @SerializedName("type") val type: String = "STRING",
    @SerializedName("description") val description: String
)

data class GeminiToolResponse(
    @SerializedName("toolResponse") val toolResponse: ToolResponsePayload
)

data class ToolResponsePayload(
    @SerializedName("functionResponses") val functionResponses: List<FunctionResponseItem>
)

data class FunctionResponseItem(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("response") val response: Map<String, String>
)

data class GenerationConfigPayload(
    @SerializedName("responseModalities") val responseModalities: List<String> = listOf("AUDIO"),
    @SerializedName("speechConfig") val speechConfig: SpeechConfigPayload
)

data class SpeechConfigPayload(
    @SerializedName("voiceConfig") val voiceConfig: VoiceConfigPayload
)

data class VoiceConfigPayload(
    @SerializedName("prebuiltVoiceConfig") val prebuiltVoiceConfig: PrebuiltVoiceConfigPayload
)

data class PrebuiltVoiceConfigPayload(
    @SerializedName("voiceName") val voiceName: String
)

data class ContentPayload(
    @SerializedName("parts") val parts: List<PartTextPayload>
)

data class PartTextPayload(
    @SerializedName("text") val text: String
)

data class GeminiRealtimeInput(
    @SerializedName("realtimeInput") val realtimeInput: RealtimeAudioInput
)

data class RealtimeAudioInput(
    @SerializedName("audio") val audio: RealtimeAudioPayload
)

data class RealtimeAudioPayload(
    @SerializedName("mimeType") val mimeType: String = "audio/pcm;rate=16000",
    @SerializedName("data") val data: String
)

// Response Models
data class GeminiBidiServerResponse(
    @SerializedName("serverContent") val serverContent: ServerContentPayload? = null
)

data class ServerContentPayload(
    @SerializedName("modelTurn") val modelTurn: ModelTurnPayload? = null,
    @SerializedName("turnComplete") val turnComplete: Boolean = false,
    @SerializedName("interrupted") val interrupted: Boolean = false
)

data class ModelTurnPayload(
    @SerializedName("parts") val parts: List<ModelPartPayload>? = null
)

data class ModelPartPayload(
    @SerializedName("text") val text: String? = null,
    @SerializedName("inlineData") val inlineData: InlineAudioPayload? = null
)

data class InlineAudioPayload(
    @SerializedName("mimeType") val mimeType: String? = null,
    @SerializedName("data") val data: String? = null
)
