package com.jarvis.assistant.automation

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import com.google.gson.JsonParser
import com.jarvis.assistant.data.preferences.AppPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class YouTubeVideo(
    val videoId: String,
    val title: String,
    val channelTitle: String,
    val thumbnailUrl: String = ""
)

class YouTubeAutomationManager(
    private val context: Context,
    private val preferences: AppPreferences
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile
    var lastSearchResults: List<YouTubeVideo> = emptyList()
        private set

    @Volatile
    var selectedVideo: YouTubeVideo? = null

    suspend fun testApiKey(apiKey: String): Result<String> = withContext(Dispatchers.IO) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("YouTube API key is empty."))
        }
        try {
            val url = "https://www.googleapis.com/youtube/v3/search?part=snippet&q=music&type=video&maxResults=1&key=$trimmed"
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    return@withContext Result.success("YouTube API key is valid and working.")
                }
                return@withContext Result.failure(Exception(parseYouTubeError(response.code, body)))
            }
        } catch (e: Exception) {
            return@withContext Result.failure(Exception("Network error while testing key: ${e.localizedMessage ?: "Check connection"}"))
        }
    }

    suspend fun searchVideos(query: String, maxResults: Int = 6): Result<List<YouTubeVideo>> =
        withContext(Dispatchers.IO) {
            val apiKey = preferences.youtubeApiKey.trim()
            if (apiKey.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("YouTube API key is not configured. Add it in Settings -> API Configuration.")
                )
            }
            try {
                val encodedQ = URLEncoder.encode(query.trim(), "UTF-8")
                val url = "https://www.googleapis.com/youtube/v3/search?part=snippet&q=$encodedQ&type=video&maxResults=$maxResults&key=$apiKey"
                val request = Request.Builder().url(url).get().build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(Exception(parseYouTubeError(response.code, body)))
                    }
                    val root = JsonParser.parseString(body).asJsonObject
                    val items = root.getAsJsonArray("items") ?: return@withContext Result.success(emptyList())
                    val videos = mutableListOf<YouTubeVideo>()
                    for (i in 0 until items.size()) {
                        val item = items.get(i).asJsonObject
                        val idObj = item.getAsJsonObject("id") ?: continue
                        val videoId = idObj.get("videoId")?.asString ?: continue
                        val snippet = item.getAsJsonObject("snippet") ?: continue
                        val title = snippet.get("title")?.asString ?: "Untitled"
                        val channel = snippet.get("channelTitle")?.asString ?: ""
                        val thumb = snippet.getAsJsonObject("thumbnails")
                            ?.getAsJsonObject("medium")
                            ?.get("url")?.asString ?: ""
                        videos.add(YouTubeVideo(videoId, title, channel, thumb))
                    }
                    lastSearchResults = videos
                    if (videos.isNotEmpty()) {
                        selectedVideo = videos.first()
                    }
                    return@withContext Result.success(videos)
                }
            } catch (e: Exception) {
                return@withContext Result.failure(
                    Exception("Network failure searching YouTube: ${e.localizedMessage ?: "Unknown error"}")
                )
            }
        }

    fun openVideo(videoId: String): Boolean {
        return try {
            val appIntent = Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$videoId")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (appIntent.resolveActivity(context.packageManager) != null) {
                context.startActivity(appIntent)
                true
            } else {
                val webIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://www.youtube.com/watch?v=$videoId")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(webIntent)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    fun openYouTubeSearchFallback(query: String): Boolean {
        return try {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val intent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=$encoded")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun sendMediaControl(keyCode: Int): Boolean {
        return try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
            val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
            audioManager.dispatchMediaKeyEvent(down)
            audioManager.dispatchMediaKeyEvent(up)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun parseYouTubeError(code: Int, body: String): String {
        return try {
            val json = JsonParser.parseString(body).asJsonObject
            val error = json.getAsJsonObject("error")
            val errors = error?.getAsJsonArray("errors")
            val reason = if (errors != null && errors.size() > 0) {
                errors.get(0).asJsonObject.get("reason")?.asString ?: ""
            } else ""
            when {
                reason == "quotaExceeded" || reason == "dailyLimitExceeded" ->
                    "YouTube API daily quota exceeded. Try again tomorrow or use another key."
                reason == "keyInvalid" || code == 400 ->
                    "Invalid YouTube API key. Please check your key in Settings."
                reason == "accessNotConfigured" ->
                    "YouTube Data API v3 is not enabled for this API key in Google Cloud."
                code == 403 ->
                    "YouTube API access forbidden (403): ${error?.get("message")?.asString ?: "Check API key restrictions"}"
                else ->
                    "YouTube API error ($code): ${error?.get("message")?.asString ?: "Request failed"}"
            }
        } catch (_: Exception) {
            "YouTube API error (HTTP $code)."
        }
    }
}
