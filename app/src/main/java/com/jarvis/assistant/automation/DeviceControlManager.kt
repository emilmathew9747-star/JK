package com.jarvis.assistant.automation

import android.Manifest
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.jarvis.assistant.receiver.KallDeviceAdminReceiver
import com.jarvis.assistant.service.HandsFreeState
import com.jarvis.assistant.service.KallAccessibilityService
import com.jarvis.assistant.service.UiCommandEvent

data class ControlResult(
    val success: Boolean,
    val message: String,
    val requiresPermission: String? = null
)

class DeviceControlManager(private val context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    @Volatile
    private var isFlashlightOn = false

    // ==================== VOLUME ====================

    fun increaseVolume(streamType: Int = AudioManager.STREAM_MUSIC): ControlResult {
        return try {
            audioManager.adjustStreamVolume(streamType, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            val pct = getVolumePercent(streamType)
            ControlResult(true, "Volume increased to $pct percent.")
        } catch (_: SecurityException) {
            ControlResult(false, "Do Not Disturb access is required to change that volume stream.")
        }
    }

    fun decreaseVolume(streamType: Int = AudioManager.STREAM_MUSIC): ControlResult {
        return try {
            audioManager.adjustStreamVolume(streamType, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            val pct = getVolumePercent(streamType)
            ControlResult(true, "Volume decreased to $pct percent.")
        } catch (_: SecurityException) {
            ControlResult(false, "Do Not Disturb access is required to change that volume stream.")
        }
    }

    fun muteVolume(mute: Boolean, streamType: Int = AudioManager.STREAM_MUSIC): ControlResult {
        return try {
            val dir = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
            audioManager.adjustStreamVolume(streamType, dir, AudioManager.FLAG_SHOW_UI)
            ControlResult(true, if (mute) "Volume muted." else "Volume unmuted.")
        } catch (_: SecurityException) {
            ControlResult(false, "Cannot change mute state: Do Not Disturb permission required.")
        }
    }

    fun setVolumePercent(percent: Int, streamType: Int = AudioManager.STREAM_MUSIC): ControlResult {
        val clamped = percent.coerceIn(0, 100)
        val max = audioManager.getStreamMaxVolume(streamType)
        val target = ((clamped / 100.0) * max).toInt().coerceIn(0, max)
        return try {
            audioManager.setStreamVolume(streamType, target, AudioManager.FLAG_SHOW_UI)
            val streamName = when (streamType) {
                AudioManager.STREAM_RING -> "Ringtone"
                AudioManager.STREAM_ALARM -> "Alarm"
                else -> "Media"
            }
            ControlResult(true, "$streamName volume set to $clamped percent.")
        } catch (_: SecurityException) {
            ControlResult(false, "Cannot change that volume stream without Do Not Disturb access.")
        }
    }

    private fun getVolumePercent(streamType: Int): Int {
        val max = audioManager.getStreamMaxVolume(streamType).coerceAtLeast(1)
        val cur = audioManager.getStreamVolume(streamType)
        return ((cur * 100.0) / max).toInt()
    }

    // ==================== BRIGHTNESS ====================

    fun canWriteSystemSettings(): Boolean = Settings.System.canWrite(context)

    fun openWriteSettingsPermission() {
        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun setBrightnessPercent(percent: Int): ControlResult {
        if (!canWriteSystemSettings()) {
            openWriteSettingsPermission()
            return ControlResult(
                false,
                "Modify System Settings permission is required to adjust brightness. I've opened the permission screen.",
                requiresPermission = Settings.ACTION_MANAGE_WRITE_SETTINGS
            )
        }
        val clamped = percent.coerceIn(1, 100)
        Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        )
        val value = ((clamped / 100.0) * 255).toInt().coerceIn(1, 255)
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
        return ControlResult(true, "Screen brightness set to $clamped percent.")
    }

    fun adjustBrightness(increase: Boolean): ControlResult {
        if (!canWriteSystemSettings()) {
            openWriteSettingsPermission()
            return ControlResult(
                false,
                "Modify System Settings permission is required to adjust brightness. I've opened the permission screen.",
                requiresPermission = Settings.ACTION_MANAGE_WRITE_SETTINGS
            )
        }
        val current = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        val currentPct = ((current / 255.0) * 100).toInt()
        val nextPct = if (increase) (currentPct + 20).coerceAtMost(100) else (currentPct - 20).coerceAtLeast(5)
        return setBrightnessPercent(nextPct)
    }

    fun setAutoBrightness(enable: Boolean): ControlResult {
        if (!canWriteSystemSettings()) {
            openWriteSettingsPermission()
            return ControlResult(false, "Please grant Modify System Settings permission first.")
        }
        val mode = if (enable) {
            Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        } else {
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        }
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, mode)
        return ControlResult(true, if (enable) "Automatic brightness enabled." else "Manual brightness enabled.")
    }

    // ==================== FLASHLIGHT ====================

    private fun findTorchCameraId(): String? {
        return cameraManager.cameraIdList.firstOrNull { id ->
            val chars = cameraManager.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    }

    fun setFlashlight(enable: Boolean): ControlResult {
        return try {
            val cameraId = findTorchCameraId()
                ?: return ControlResult(false, "This device does not have a camera flashlight.")
            cameraManager.setTorchMode(cameraId, enable)
            isFlashlightOn = enable
            ControlResult(true, if (enable) "Flashlight turned on." else "Flashlight turned off.")
        } catch (e: Exception) {
            ControlResult(false, "Unable to control flashlight: ${e.localizedMessage ?: "Camera in use"}")
        }
    }

    fun toggleFlashlight(): ControlResult = setFlashlight(!isFlashlightOn)

    // ==================== BLUETOOTH ====================

    fun getBluetoothStatus(): String {
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = bm?.adapter
        if (adapter == null) return "Bluetooth is not supported on this device."
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            return "Bluetooth permission is needed to check Bluetooth status."
        }
        return if (adapter.isEnabled) "Bluetooth is currently ON." else "Bluetooth is currently OFF."
    }

    fun openBluetoothSettings(requestedAction: String): ControlResult {
        val needsPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        runCatching { context.startActivity(intent) }
        return if (needsPerm) {
            ControlResult(
                false,
                "Bluetooth permission is required for status checks and Android restricts third-party apps from toggling Bluetooth directly. I opened Bluetooth settings.",
                requiresPermission = Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            ControlResult(
                true,
                "Android restricts direct Bluetooth toggling by apps, so I opened Bluetooth settings for you to $requestedAction Bluetooth."
            )
        }
    }

    // ==================== WI-FI & MOBILE DATA ====================

    fun getNetworkStatus(): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return "No active internet connection detected."
        val caps = cm.getNetworkCapabilities(network) ?: return "Network status unavailable."
        val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        return when {
            wifi && cellular -> "Both Wi-Fi and Mobile Data are connected."
            wifi -> "Wi-Fi is connected."
            cellular -> "Mobile Data is connected."
            else -> "Connected to another network."
        }
    }

    fun openWifiPanel(): ControlResult {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_WIFI)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        return try {
            context.startActivity(intent)
            ControlResult(true, "Opened Wi-Fi settings panel. Toggle Wi-Fi there.")
        } catch (_: Exception) {
            ControlResult(false, "Unable to open Wi-Fi settings panel.")
        }
    }

    fun openMobileDataPanel(): ControlResult {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
        } else {
            Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
        }.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        return try {
            context.startActivity(intent)
            ControlResult(true, "Opened Mobile Data and Internet panel. Toggle Mobile Data there.")
        } catch (_: Exception) {
            ControlResult(false, "Unable to open Mobile Data settings.")
        }
    }

    // ==================== AIRPLANE MODE ====================

    fun isAirplaneModeOn(): Boolean {
        return Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
    }

    fun openAirplaneModeSettings(): ControlResult {
        val status = if (isAirplaneModeOn()) "currently ON" else "currently OFF"
        val intent = Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            ControlResult(
                true,
                "Airplane mode is $status. Android restricts apps from changing Airplane Mode directly, so I opened Airplane Mode settings."
            )
        } catch (_: Exception) {
            ControlResult(false, "Unable to open Airplane Mode settings.")
        }
    }

    // ==================== LOCK SCREEN ====================

    fun isDeviceAdminActive(): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val comp = ComponentName(context, KallDeviceAdminReceiver::class.java)
        return dpm.isAdminActive(comp)
    }

    fun lockScreen(): ControlResult {
        // 1. Prefer Device Admin lockNow() — works across API levels and from background
        try {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val comp = ComponentName(context, KallDeviceAdminReceiver::class.java)
            if (dpm.isAdminActive(comp)) {
                dpm.lockNow()
                return ControlResult(true, "Phone locked.")
            }
        } catch (_: SecurityException) {
            // Fall through to Accessibility or permission prompt
        }

        // 2. Fallback to Accessibility global lock action (Android 9+)
        if (KallAccessibilityService.instance?.lockScreenNow() == true) {
            return ControlResult(true, "Phone locked.")
        }

        // 3. Neither permission is active — emit Device Admin setup event and truthfully report failure
        HandsFreeState.emitUiEvent(
            UiCommandEvent.RequestDeviceAdmin(
                "Screen Lock Admin permission is required for KALL to lock your phone."
            )
        )
        return ControlResult(
            false,
            "Screen lock permission is not enabled. Please activate Screen Lock Admin or Accessibility in KALL Permission Center."
        )
    }

    // ==================== BATTERY SAVER & OTHER CONTROLS ====================

    fun openBatterySaverSettings(): ControlResult {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isPowerSaveMode) {
            return ControlResult(true, "Battery Saver is already ON.")
        }
        val intent = Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            ControlResult(
                true,
                "Android restricts apps from toggling Battery Saver directly, so I opened Battery Saver settings for you."
            )
        } catch (_: Exception) {
            ControlResult(false, "Unable to open Battery Saver settings on this device.")
        }
    }

    fun setAutoRotate(enable: Boolean): ControlResult {
        if (!canWriteSystemSettings()) {
            openWriteSettingsPermission()
            return ControlResult(false, "Modify System Settings permission is required to toggle auto-rotate.")
        }
        Settings.System.putInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (enable) 1 else 0)
        return ControlResult(true, if (enable) "Auto-rotate enabled." else "Auto-rotate disabled.")
    }

    fun setDoNotDisturb(enable: Boolean): ControlResult {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
            return ControlResult(
                false,
                "Do Not Disturb access is required. I've opened Notification Policy settings for you."
            )
        }
        val filter = if (enable) {
            NotificationManager.INTERRUPTION_FILTER_NONE
        } else {
            NotificationManager.INTERRUPTION_FILTER_ALL
        }
        nm.setInterruptionFilter(filter)
        return ControlResult(true, if (enable) "Do Not Disturb enabled." else "Do Not Disturb disabled.")
    }

    fun getBatteryInfo(): ControlResult {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val isCharging = bm.isCharging
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val saver = if (pm.isPowerSaveMode) "Battery saver is ON." else "Battery saver is OFF."
        val status = if (isCharging) "charging" else "not charging"
        return ControlResult(true, "Battery is at $level percent and $status. $saver")
    }

    fun getDeviceInfo(): ControlResult {
        val info = "Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})."
        return ControlResult(true, info)
    }

    fun openSettingsScreen(action: String, label: String): ControlResult {
        return try {
            val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(intent)
            ControlResult(true, "Opened $label.")
        } catch (_: Exception) {
            ControlResult(false, "Could not open $label.")
        }
    }

    fun openAppDetailsSettings(): ControlResult {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            ControlResult(true, "Opened KALL app settings.")
        } catch (_: Exception) {
            ControlResult(false, "Unable to open KALL app settings.")
        }
    }

    fun openCamera(): ControlResult {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return ControlResult(
                false,
                "Camera permission is required before opening the camera.",
                requiresPermission = Manifest.permission.CAMERA
            )
        }
        return try {
            val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ControlResult(true, "Opening camera.")
        } catch (_: Exception) {
            ControlResult(false, "No camera app found.")
        }
    }

    fun launchAppByName(queryName: String): ControlResult {
        val raw = queryName.trim().lowercase()
        if (raw.isEmpty()) return ControlResult(false, "Which app would you like me to open?")
        val normalizedQuery = raw.replace(Regex("[^a-z0-9]"), "")
        val pm = context.packageManager

        val knownPackages = mapOf(
            "googleplay" to "com.android.vending",
            "googleplaystore" to "com.android.vending",
            "playstore" to "com.android.vending",
            "youtube" to "com.google.android.youtube",
            "whatsapp" to "com.whatsapp",
            "gmail" to "com.google.android.gm",
            "maps" to "com.google.android.apps.maps",
            "googlemaps" to "com.google.android.apps.maps",
            "chrome" to "com.android.chrome",
            "instagram" to "com.instagram.android",
            "insta" to "com.instagram.android",
            "spotify" to "com.spotify.music"
        )
        knownPackages[normalizedQuery]?.let { pkg ->
            pm.getLaunchIntentForPackage(pkg)?.let { launchIntent ->
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                return ControlResult(true, "Opening $queryName.")
            }
        }

        val mainIntent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        val match = apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase().replace(Regex("[^a-z0-9]"), "") == normalizedQuery
        } ?: apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase().contains(raw)
        } ?: apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase().replace(Regex("[^a-z0-9]"), "").contains(normalizedQuery)
        }

        if (match == null) {
            return ControlResult(false, "I couldn't find an installed app named $queryName.")
        }

        val label = match.loadLabel(pm).toString()
        val launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return ControlResult(false, "Cannot launch $label.")
        context.startActivity(launchIntent)
        return ControlResult(true, "Opening $label.")
    }
}
