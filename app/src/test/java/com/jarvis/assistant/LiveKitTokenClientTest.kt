package com.jarvis.assistant

import com.jarvis.assistant.data.model.GeminiConstants
import com.jarvis.assistant.network.LiveKitTokenClient
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

class LiveKitTokenClientTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private var lastAuthHeader: String? = null
    private var lastRequestBody: String? = null

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/token") { exchange ->
            lastAuthHeader = exchange.requestHeaders.getFirst("Authorization")
            lastRequestBody = exchange.requestBody.bufferedReader().readText()
            if (lastAuthHeader == "Bearer invalid-secret") {
                val err = """{"error":"Unauthorized"}""".toByteArray()
                exchange.sendResponseHeaders(401, err.size.toLong())
                exchange.responseBody.use { it.write(err) }
                return@createContext
            }
            val resp = """
                {
                  "token": "eyJhbGciOiJIUzI1NiJ9.payload.sig",
                  "livekitUrl": "wss://kall-test.livekit.cloud",
                  "roomName": "kall-room-test",
                  "participantName": "kall-pixel",
                  "geminiLiveModel": "gemini-3.1-flash-live-preview",
                  "voice": "Aoede"
                }
            """.trimIndent().toByteArray()
            exchange.sendResponseHeaders(200, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.createContext("/health") { exchange ->
            val resp = """
                {
                  "status": "ok",
                  "service": "kall-token-server",
                  "geminiLiveModel": "gemini-3.1-flash-live-preview",
                  "authRequired": true,
                  "livekitConfigured": true
                }
            """.trimIndent().toByteArray()
            exchange.sendResponseHeaders(200, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `rejects blank or non-http backend urls`() = runBlocking {
        val client = LiveKitTokenClient()
        val blank = client.fetchToken("", "", "room", "user", "Boss", "Assistant", "", GeminiConstants.LIVEKIT_DEFAULT_MODEL, "Aoede")
        assertTrue(blank.isFailure)

        val badScheme = client.fetchToken("ftp://example.com", "", "room", "user", "Boss", "Assistant", "", GeminiConstants.LIVEKIT_DEFAULT_MODEL, "Aoede")
        assertTrue(badScheme.isFailure)
    }

    @Test
    fun `fetches token with bearer header and parses response`() = runBlocking {
        val client = LiveKitTokenClient()
        val result = client.fetchToken(
            backendBaseUrl = baseUrl,
            authToken = "super-token",
            roomName = "kall-room-test",
            participantName = "kall-pixel",
            userName = "Emil",
            personality = "Jarvis",
            memoryBlock = "User name: Emil",
            model = GeminiConstants.LIVEKIT_DEFAULT_MODEL,
            voice = "Aoede"
        )
        assertTrue(result.isSuccess)
        val tok = result.getOrThrow()
        assertEquals("wss://kall-test.livekit.cloud", tok.livekitUrl)
        assertEquals("gemini-3.1-flash-live-preview", tok.geminiLiveModel)
        assertEquals("Bearer super-token", lastAuthHeader)
        assertTrue(lastRequestBody.orEmpty().contains("kall-room-test"))
    }

    @Test
    fun `reports unauthorized 401 cleanly`() = runBlocking {
        val client = LiveKitTokenClient()
        val result = client.fetchToken(
            backendBaseUrl = baseUrl,
            authToken = "invalid-secret",
            roomName = "kall-room-test",
            participantName = "kall-pixel",
            userName = "Emil",
            personality = "Jarvis",
            memoryBlock = "",
            model = GeminiConstants.LIVEKIT_DEFAULT_MODEL,
            voice = "Aoede"
        )
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("401"))
    }

    @Test
    fun `checks backend health endpoint`() = runBlocking {
        val client = LiveKitTokenClient()
        val result = client.checkHealth(baseUrl)
        assertTrue(result.isSuccess)
        val health = result.getOrThrow()
        assertEquals("ok", health.status)
        assertTrue(health.livekitConfigured)
        assertTrue(health.authRequired)
        assertEquals("gemini-3.1-flash-live-preview", health.geminiLiveModel)
    }

    @Test
    fun `gemini live default is verified 3_1 live preview and not 3_5 flash`() {
        assertEquals("gemini-3.1-flash-live-preview", GeminiConstants.LIVEKIT_DEFAULT_MODEL)
        assertFalse(GeminiConstants.LIVEKIT_SUPPORTED_MODELS.contains("gemini-3.5-flash"))
        assertTrue(GeminiConstants.LIVEKIT_SUPPORTED_MODELS.contains("gemini-3.1-flash-live-preview"))
    }
}
