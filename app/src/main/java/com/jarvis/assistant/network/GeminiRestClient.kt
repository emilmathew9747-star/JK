package com.jarvis.assistant.network

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jarvis.assistant.data.preferences.AppPreferences
import com.jarvis.assistant.memory.MemoryManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Lightweight Gemini REST client for answering general questions in Hands-Free mode
 * using the user's configured Gemini API key and memory context.
 */
class GeminiRestClient(
    private val preferences: AppPreferences,
    private val memoryManager: MemoryManager
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun askQuestion(query: String): Result<String> = withContext(Dispatchers.IO) {
        val isGrok = preferences.aiProvider == com.jarvis.assistant.data.model.GeminiConstants.PROVIDER_GROK
        val memoryBlock = memoryManager.buildPromptMemoryBlock()
        val userName = preferences.userName.ifBlank { "Boss" }
        val systemText = buildString {
            append("You are KALL, an ultra-sharp, bold, and super-intelligent AI personal assistant for $userName. ")
            append("Answer directly, confidently, and smartly like a top-tier super-LLM. ")
            append("Keep responses to 1 or 2 crisp spoken sentences with zero filler, no markdown, and no emojis. ")
            if (memoryBlock.isNotBlank()) {
                append("\n\n").append(memoryBlock)
            }
        }

        if (isGrok) {
            return@withContext askGrok(query, systemText)
        }

        val apiKey = preferences.apiKey.trim()
        if (apiKey.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("Gemini API key is not set. Please configure it in Settings.")
            )
        }

        val payload = mapOf(
            "system_instruction" to mapOf("parts" to listOf(mapOf("text" to systemText))),
            "contents" to listOf(
                mapOf("role" to "user", "parts" to listOf(mapOf("text" to query)))
            ),
            "generationConfig" to mapOf(
                "temperature" to 0.6,
                "maxOutputTokens" to 180,
                "thinkingConfig" to mapOf("thinkingBudget" to 0)
            )
        )

        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-lite:generateContent?key=$apiKey"
        val request = Request.Builder()
            .url(url)
            .post(gson.toJson(payload).toRequestBody(jsonMedia))
            .build()

        return@withContext try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val apiDetail = runCatching {
                        JsonParser.parseString(body).asJsonObject
                            .getAsJsonObject("error")
                            ?.get("message")?.asString
                    }.getOrNull()
                    val errMsg = when (response.code) {
                        400, 401, 403 -> "Gemini API key error (${response.code}): ${apiDetail ?: "Check your Gemini API key in Settings."}"
                        429 -> "Gemini API rate limit reached. Please wait a moment."
                        else -> "Gemini API error (${response.code}): ${apiDetail ?: "Request failed."}"
                    }
                    return@withContext Result.failure(Exception(errMsg))
                }
                val root = JsonParser.parseString(body).asJsonObject
                val text = root.getAsJsonArray("candidates")
                    ?.get(0)?.asJsonObject
                    ?.getAsJsonObject("content")
                    ?.getAsJsonArray("parts")
                    ?.get(0)?.asJsonObject
                    ?.get("text")?.asString?.trim()
                if (text.isNullOrBlank()) {
                    Result.failure(Exception("KALL received an empty response."))
                } else {
                    Result.success(text)
                }
            }
        } catch (e: Exception) {
            Result.failure(Exception("Network error: ${e.localizedMessage ?: "Check internet connection"}"))
        }
    }

    private fun askGrok(query: String, systemText: String): Result<String> {
        val grokKey = preferences.grokApiKey.trim()
        if (grokKey.isEmpty()) {
            return Result.failure(
                IllegalStateException("Grok API key is not set. Please configure it in Settings.")
            )
        }
        val payload = mapOf(
            "model" to preferences.grokModel,
            "messages" to listOf(
                mapOf("role" to "system", "content" to systemText),
                mapOf("role" to "user", "content" to query)
            ),
            "temperature" to 0.6,
            "max_tokens" to 180
        )
        val request = Request.Builder()
            .url("https://api.x.ai/v1/chat/completions")
            .addHeader("Authorization", "Bearer $grokKey")
            .post(gson.toJson(payload).toRequestBody(jsonMedia))
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return Result.failure(Exception("Grok API error (${response.code}): Check your Grok API key in Settings."))
                }
                val root = JsonParser.parseString(body).asJsonObject
                val text = root.getAsJsonArray("choices")
                    ?.get(0)?.asJsonObject
                    ?.getAsJsonObject("message")
                    ?.get("content")?.asString?.trim()
                if (text.isNullOrBlank()) {
                    Result.failure(Exception("Grok returned an empty response."))
                } else {
                    Result.success(text)
                }
            }
        } catch (e: Exception) {
            Result.failure(Exception("Grok network error: ${e.localizedMessage ?: "Check internet connection"}"))
        }
    }
}
