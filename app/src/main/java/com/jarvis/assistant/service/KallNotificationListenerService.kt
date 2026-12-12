package com.jarvis.assistant.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Reads active notifications only when the user explicitly grants Notification Listener access.
 */
class KallNotificationListenerService : NotificationListenerService() {

    companion object {
        @Volatile
        var instance: KallNotificationListenerService? = null
            private set

        fun isPermissionGranted(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val cn = ComponentName(context, KallNotificationListenerService::class.java)
            return flat.split(":").any { it.equals(cn.flattenToString(), ignoreCase = true) }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        instance = null
    }

    fun getReadableNotifications(limit: Int = 5): List<String> {
        val active: Array<StatusBarNotification> = try {
            activeNotifications ?: emptyArray()
        } catch (_: Exception) {
            emptyArray()
        }
        return active
            .filter { !it.isOngoing && it.packageName != packageName }
            .take(limit)
            .mapNotNull { sbn ->
                val extras = sbn.notification.extras
                val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
                if (title.isEmpty() && text.isEmpty()) null
                else "$title: $text".trim(':', ' ')
            }
    }
}
