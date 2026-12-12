package com.jarvis.assistant.network

import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class LiveKitTokenResponse(
    val token: String,
    val livekitUrl: String,
    val roomName: String,
    val participantName: String,
    val geminiLiveModel: String,
    val voice: String
)

data class BackendHealthResponse(
    val status: String,
    val service: String,
    val geminiLiveModel: String,
    val authRequired: Boolean,
    val livekitConfigured: Boolean
)

/**
 * Fetches short-lived LiveKit room access tokens from KALL's trusted Python backend.
 * LiveKit API secrets and Google Gemini keys remain strictly on the backend.
 */
class LiveKitTokenClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun fetchToken(
        backendBaseUrl: String,
        authToken: String,
        roomName: String,
        participantName: String,
        userName: String,
        personality: String,
        memoryBlock: String,
        model: String,
        voice: String
    ): Result<LiveKitTokenResponse> = withContext(Dispatchers.IO) {
        val cleanBase = backendBaseUrl.trim().trimEnd('/')
        if (cleanBase.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("LiveKit Backend URL is not configured. Add it in Settings -> LiveKit Backend.")
            )
        }
        if (!cleanBase.startsWith("https://") && !cleanBase.startsWith("http://")) {
            return@withContext Result.failure(
                IllegalArgumentException("Backend URL must start with https:// (or http:// for local testing).")
            )
        }

        val payload = mapOf(
            "roomName" to roomName.ifBlank { "kall-room-default" },
            "participantName" to participantName.ifBlank { "kall-android" },
            "userName" to userName.ifBlank { "Boss" },
            "personality" to personality,
            "memoryBlock" to memoryBlock.take(4000),
            "model" to model,
            "voice" to voice
        )

        val reqBuilder = Request.Builder()
            .url("$cleanBase/token")
            .post(gson.toJson(payload).toRequestBody(jsonMediaType))
            .addHeader("Accept", "application/json")

        if (authToken.isNotBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer ${authToken.trim()}")
        }

        try {
            client.newCall(reqBuilder.build()).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val serverErr = extractErrorMessage(rawBody)
                    val friendly = when (response.code) {
                        401 -> "Backend rejected authentication token (401 Unauthorized). Check your Server Auth Token in Settings."
                        500 -> "Backend LiveKit credentials are missing on the server (500): $serverErr"
                        else -> "Token server returned HTTP ${response.code}: $serverErr"
                    }
                    return@withContext Result.failure(IllegalStateException(friendly))
                }
                val root = JsonParser.parseString(rawBody).asJsonObject
                val token = root.get("token")?.asString.orEmpty()
                val lkUrl = root.get("livekitUrl")?.asString.orEmpty()
                val respRoom = root.get("roomName")?.asString ?: roomName
                val respParticipant = root.get("participantName")?.asString ?: participantName
                val respModel = root.get("geminiLiveModel")?.asString ?: model
                val respVoice = root.get("voice")?.asString ?: voice

                if (token.isBlank() || lkUrl.isBlank()) {
                    return@withContext Result.failure(
                        IllegalStateException("Token server response missing token or livekitUrl.")
                    )
                }
                Result.success(
                    LiveKitTokenResponse(
                        token = token,
                        livekitUrl = lkUrl,
                        roomName = respRoom,
                        participantName = respParticipant,
                        geminiLiveModel = respModel,
                        voice = respVoice
                    )
                )
            }
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: "Network failure"
            val hint = if (cleanBase.startsWith("http://") && msg.contains("CLEARTEXT", ignoreCase = true)) {
                "Android blocked cleartext HTTP. Use an HTTPS backend URL."
            } else {
                "Unable to reach KALL backend at $cleanBase: $msg"
            }
            Result.failure(IllegalStateException(hint, e))
        }
    }

    suspend fun checkHealth(backendBaseUrl: String): Result<BackendHealthResponse> =
        withContext(Dispatchers.IO) {
            val cleanBase = backendBaseUrl.trim().trimEnd('/')
            if (!cleanBase.startsWith("https://") && !cleanBase.startsWith("http://")) {
                return@withContext Result.failure(
                    IllegalArgumentException("Enter a valid https:// backend URL first.")
                )
            }
            val request = Request.Builder()
                .url("$cleanBase/health")
                .get()
                .addHeader("Accept", "application/json")
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(
                            IllegalStateException("Health check failed (HTTP ${response.code})")
                        )
                    }
                    val root = JsonParser.parseString(rawBody).asJsonObject
                    Result.success(
                        BackendHealthResponse(
                            status = root.get("status")?.asString ?: "unknown",
                            service = root.get("service")?.asString ?: "kall-token-server",
                            geminiLiveModel = root.get("geminiLiveModel")?.asString ?: "",
                            authRequired = root.get("authRequired")?.asBoolean ?: false,
                            livekitConfigured = root.get("livekitConfigured")?.asBoolean ?: false
                        )
                    )
                }
            } catch (e: Exception) {
                Result.failure(
                    IllegalStateException("Backend unreachable: ${e.localizedMessage ?: "Connection failed"}", e)
                )
            }
        }

    private fun extractErrorMessage(body: String): String {
        return try {
            val json = JsonParser.parseString(body).asJsonObject
            json.get("error")?.asString ?: body.take(180)
        } catch (_: Exception) {
            body.take(180).ifBlank { "Unknown error" }
        }
    }
}
