package com.jarvis.assistant.service

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.jarvis.assistant.data.preferences.AppPreferences
import java.util.Locale
import java.util.UUID

/**
 * Manages Android TextToSpeech for KALL hands-free spoken responses.
 */
class KallTtsManager(
    context: Context,
    private val preferences: AppPreferences
) : TextToSpeech.OnInitListener {

    companion object {
        private const val TAG = "KallTtsManager"
    }

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    @Volatile private var isReady = false
    private val pendingQueue = mutableListOf<Pair<String, (() -> Unit)?>>()
    private val completionCallbacks = mutableMapOf<String, () -> Unit>()

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale.getDefault())
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale.US)
            }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    utteranceId?.let { id ->
                        completionCallbacks.remove(id)?.invoke()
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    utteranceId?.let { id ->
                        completionCallbacks.remove(id)?.invoke()
                    }
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    utteranceId?.let { id ->
                        completionCallbacks.remove(id)?.invoke()
                    }
                }
            })
            isReady = true
            synchronized(pendingQueue) {
                pendingQueue.forEach { (text, cb) -> speak(text, cb) }
                pendingQueue.clear()
            }
        } else {
            Log.e(TAG, "TextToSpeech init failed with status=$status")
        }
    }

    fun speak(text: String, onDone: (() -> Unit)? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            onDone?.invoke()
            return
        }
        if (!isReady) {
            synchronized(pendingQueue) {
                pendingQueue.add(clean to onDone)
            }
            return
        }
        tts?.setSpeechRate(preferences.ttsSpeechRate.coerceIn(0.6f, 1.8f))
        tts?.setPitch(preferences.ttsPitch.coerceIn(0.6f, 1.6f))
        val utteranceId = UUID.randomUUID().toString()
        if (onDone != null) {
            completionCallbacks[utteranceId] = onDone
        }
        val params = Bundle()
        val result = tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        if (result != TextToSpeech.SUCCESS) {
            completionCallbacks.remove(utteranceId)?.invoke()
        }
    }

    fun stop() {
        completionCallbacks.clear()
        tts?.stop()
    }

    fun shutdown() {
        completionCallbacks.clear()
        tts?.stop()
        tts?.shutdown()
        tts = null
        isReady = false
    }
}
