package com.jarvis.assistant.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.service.HandsFreeService

/**
 * Restarts Hands-Free Service on boot only if enabled by the user and permitted by Android.
 * Note: On Android 14+ (API 34+), starting a microphone foreground service from BOOT_COMPLETED
 * may be restricted unless exempted by the system.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = (context.applicationContext as? JarvisApp)?.preferences ?: return
        if (!prefs.isHandsFreeEnabled || !prefs.isStartOnBoot) return

        try {
            val serviceIntent = Intent(context, HandsFreeService::class.java).apply {
                action = HandsFreeService.ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        } catch (e: Exception) {
            Log.w("BootReceiver", "Android restricted starting microphone service on boot: ${e.message}")
        }
    }
}
