package com.jarvis.assistant.ui.settings

import android.Manifest
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.R
import com.jarvis.assistant.data.model.GeminiConstants
import com.jarvis.assistant.data.preferences.AppPreferences
import com.jarvis.assistant.databinding.ActivitySettingsBinding
import com.jarvis.assistant.receiver.KallDeviceAdminReceiver
import com.jarvis.assistant.service.HandsFreeService
import com.jarvis.assistant.service.HandsFreeState
import com.jarvis.assistant.service.KallAccessibilityService
import com.jarvis.assistant.service.KallNotificationListenerService
import com.jarvis.assistant.ui.memory.MemoryActivity
import kotlinx.coroutines.launch
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var app: JarvisApp
    private lateinit var preferences: AppPreferences

    private enum class PermStatus(val label: String, val colorRes: Int) {
        ENABLED("Enabled", R.color.status_green),
        NOT_ENABLED("Not enabled", R.color.status_amber),
        PERMISSION_REQUIRED("Permission required", R.color.status_red),
        SETUP_INCOMPLETE("Setup incomplete", R.color.status_amber)
    }

    private data class PermissionItem(
        val id: String,
        val title: String,
        val purpose: String,
        val status: PermStatus,
        val actionLabel: String,
        val onAction: () -> Unit
    )

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        renderPermissionCenter()
        Toast.makeText(
            this,
            if (granted) "Permission granted." else "Permission denied. You can enable it in App Settings.",
            Toast.LENGTH_SHORT
        ).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.settingsRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        app = JarvisApp.instance
        preferences = app.preferences

        setupSpinners()
        loadSavedSettings()
        setupListeners()
        renderPermissionCenter()
    }

    override fun onResume() {
        super.onResume()
        renderPermissionCenter()
    }

    private fun setupSpinners() {
        binding.spinnerModel.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            GeminiConstants.LIVEKIT_SUPPORTED_MODELS
        )
        binding.spinnerVoice.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            GeminiConstants.SUPPORTED_VOICES
        )
        binding.spinnerPersonality.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            GeminiConstants.SUPPORTED_PERSONALITIES
        )
    }

    private fun loadSavedSettings() {
        binding.etBackendUrl.setText(preferences.backendBaseUrl)
        binding.etBackendAuthToken.setText(preferences.backendAuthToken)
        binding.etRoomName.setText(preferences.liveKitRoomName)
        binding.etYouTubeApiKey.setText(preferences.youtubeApiKey)
        binding.etApiKey.setText(preferences.apiKey)
        binding.etUserName.setText(preferences.userName)

        val modelIdx = GeminiConstants.LIVEKIT_SUPPORTED_MODELS.indexOf(preferences.liveKitModel)
        binding.spinnerModel.setSelection(if (modelIdx >= 0) modelIdx else 0)

        val voiceIdx = GeminiConstants.SUPPORTED_VOICES.indexOf(preferences.liveKitVoice)
        binding.spinnerVoice.setSelection(if (voiceIdx >= 0) voiceIdx else 0)

        val persIdx = GeminiConstants.SUPPORTED_PERSONALITIES.indexOf(preferences.personality)
        binding.spinnerPersonality.setSelection(if (persIdx >= 0) persIdx else 0)

        val sensProgress = ((preferences.wakeWordSensitivity * 100).toInt() - 10).coerceIn(0, 90)
        binding.seekSensitivity.progress = sensProgress
        binding.tvSensitivityLabel.text = "Wake-Word Sensitivity: ${sensProgress + 10}%"

        val rateProgress = ((preferences.ttsSpeechRate - 0.6f) * 100).toInt().coerceIn(0, 120)
        binding.seekSpeechRate.progress = rateProgress
        binding.tvSpeechRateLabel.text = String.format(
            Locale.getDefault(),
            "Assistant Speech Rate: %.2fx",
            preferences.ttsSpeechRate
        )

        binding.switchContinuousMode.isChecked = preferences.isContinuousMode
        binding.switchStartOnBoot.isChecked = preferences.isStartOnBoot
        binding.switchMemoryEnabled.isChecked = preferences.isMemoryEnabled
        binding.switchAutoLearn.isChecked = preferences.isAutoLearnConsent
        binding.switchWhatsAppConfirm.isChecked = preferences.isWhatsAppConfirmRequired
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnSave.setOnClickListener { saveSettings() }

        binding.btnTestBackend.setOnClickListener {
            val url = binding.etBackendUrl.text?.toString()?.trim().orEmpty()
            binding.tvBackendStatus.visibility = View.VISIBLE
            binding.tvBackendStatus.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
            binding.tvBackendStatus.text = "Checking LiveKit token server health..."
            lifecycleScope.launch {
                val res = app.liveKitTokenClient.checkHealth(url)
                res.fold(
                    onSuccess = { h ->
                        val okColor = if (h.livekitConfigured) R.color.status_green else R.color.status_amber
                        binding.tvBackendStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, okColor))
                        binding.tvBackendStatus.text =
                            "Online (${h.service}) • LiveKit configured: ${h.livekitConfigured} • Model: ${h.geminiLiveModel}"
                    },
                    onFailure = { err ->
                        binding.tvBackendStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.status_red))
                        binding.tvBackendStatus.text = err.message ?: "Backend unreachable"
                    }
                )
            }
        }

        binding.btnTestYouTubeKey.setOnClickListener {
            val key = binding.etYouTubeApiKey.text?.toString()?.trim().orEmpty()
            binding.tvYouTubeKeyStatus.visibility = View.VISIBLE
            binding.tvYouTubeKeyStatus.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
            binding.tvYouTubeKeyStatus.text = "Testing YouTube API key..."
            lifecycleScope.launch {
                val result = app.youTubeManager.testApiKey(key)
                result.fold(
                    onSuccess = { msg ->
                        binding.tvYouTubeKeyStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.status_green))
                        binding.tvYouTubeKeyStatus.text = msg
                    },
                    onFailure = { err ->
                        binding.tvYouTubeKeyStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.status_red))
                        binding.tvYouTubeKeyStatus.text = err.message ?: "Invalid key"
                    }
                )
            }
        }

        binding.btnDeleteYouTubeKey.setOnClickListener {
            binding.etYouTubeApiKey.setText("")
            preferences.youtubeApiKey = ""
            binding.tvYouTubeKeyStatus.visibility = View.VISIBLE
            binding.tvYouTubeKeyStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            binding.tvYouTubeKeyStatus.text = "YouTube API key deleted."
        }

        binding.seekSensitivity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                binding.tvSensitivityLabel.text = "Wake-Word Sensitivity: ${progress + 10}%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        binding.seekSpeechRate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val rate = 0.6f + (progress / 100f)
                binding.tvSpeechRateLabel.text = String.format(Locale.getDefault(), "Assistant Speech Rate: %.2fx", rate)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        binding.btnManageMemories.setOnClickListener {
            startActivity(Intent(this, MemoryActivity::class.java))
        }

        binding.btnClearAllData.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear All Data?")
                .setMessage("This deletes all saved memories and conversation history.")
                .setPositiveButton("Clear") { _, _ ->
                    app.memoryManager.clearAllMemories()
                    app.chatRepository.clearHistory()
                    Toast.makeText(this, "Memories and chat history cleared.", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun renderPermissionCenter() {
        val container = binding.permissionCenterContainer
        container.removeAllViews()

        val items = buildPermissionItems()
        val dp = resources.displayMetrics.density

        items.forEach { item ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_card_rounded)
                val pad = (14 * dp).toInt()
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (10 * dp).toInt()
                }
            }

            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val tvTitle = TextView(this).apply {
                text = item.title
                setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.text_primary))
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvStatus = TextView(this).apply {
                text = item.status.label
                setTextColor(ContextCompat.getColor(this@SettingsActivity, item.status.colorRes))
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
            }
            headerRow.addView(tvTitle)
            headerRow.addView(tvStatus)

            val tvPurpose = TextView(this).apply {
                text = item.purpose
                setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.text_secondary))
                textSize = 11.5f
                setPadding(0, (4 * dp).toInt(), 0, (8 * dp).toInt())
            }

            val btnAction = Button(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = item.actionLabel
                textSize = 12f
                minHeight = (48 * dp).toInt()
                setTextColor(
                    ContextCompat.getColor(
                        this@SettingsActivity,
                        if (item.status == PermStatus.ENABLED) R.color.text_secondary else R.color.primary_cyan
                    )
                )
                setOnClickListener { item.onAction() }
            }

            card.addView(headerRow)
            card.addView(tvPurpose)
            card.addView(btnAction)
            container.addView(card)
        }
    }

    private fun buildPermissionItems(): List<PermissionItem> {
        val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else true
        val contactsGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED
        val cameraGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val bluetoothGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else true
        val writeSettingsGranted = Settings.System.canWrite(this)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val dndGranted = nm.isNotificationPolicyAccessGranted
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminComp = ComponentName(this, KallDeviceAdminReceiver::class.java)
        val deviceAdminActive = dpm.isAdminActive(adminComp)
        val accessibilityEnabled = KallAccessibilityService.isEnabled(this)
        val notifListenerEnabled = KallNotificationListenerService.isPermissionGranted(this)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryIgnored = pm.isIgnoringBatteryOptimizations(packageName)
        val handsFreeRunning = HandsFreeState.isServiceRunning.value

        return listOf(
            PermissionItem(
                id = "mic",
                title = "Microphone Permission",
                purpose = "Required for LiveKit WebRTC voice conversations and Hands-Free wake-word listening.",
                status = if (micGranted) PermStatus.ENABLED else PermStatus.PERMISSION_REQUIRED,
                actionLabel = if (micGranted) "Configure in App Settings" else "Enable Microphone",
                onAction = {
                    if (!micGranted) requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    else openAppDetails()
                }
            ),
            PermissionItem(
                id = "notifications",
                title = "Notification Permission",
                purpose = "Shows the persistent Hands-Free service indicator required by Android.",
                status = if (notifGranted) PermStatus.ENABLED else PermStatus.PERMISSION_REQUIRED,
                actionLabel = if (notifGranted) "Configure Notifications" else "Enable Notifications",
                onAction = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notifGranted) {
                        requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        openAppDetails()
                    }
                }
            ),
            PermissionItem(
                id = "contacts",
                title = "Contacts Permission (WhatsApp)",
                purpose = "Finds recipients and checks duplicate contacts before preparing WhatsApp messages or calls.",
                status = if (contactsGranted) PermStatus.ENABLED else PermStatus.PERMISSION_REQUIRED,
                actionLabel = if (contactsGranted) "Configure Contacts" else "Enable Contacts",
                onAction = {
                    if (!contactsGranted) requestPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    else openAppDetails()
                }
            ),
            PermissionItem(
                id = "device_admin",
                title = "Device Administrator (Screen Lock)",
                purpose = "Allows KALL to lock your screen immediately when you say 'Lock my phone'.",
                status = if (deviceAdminActive) PermStatus.ENABLED else PermStatus.NOT_ENABLED,
                actionLabel = if (deviceAdminActive) "Manage Device Admin" else "Activate Screen Lock Admin",
                onAction = {
                    if (!deviceAdminActive) {
                        AlertDialog.Builder(this)
                            .setTitle("Activate Screen Lock Admin")
                            .setMessage("KALL requests Device Administrator solely to execute lockNow() when you command 'Lock my phone'. You can revoke this anytime in Android Settings.")
                            .setPositiveButton("Continue") { _, _ ->
                                val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                                    putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComp)
                                    putExtra(
                                        DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                                        "Allow KALL to lock the screen when you say 'Lock my phone'."
                                    )
                                }
                                startActivity(intent)
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    } else {
                        startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                    }
                }
            ),
            PermissionItem(
                id = "accessibility",
                title = "Accessibility Service (Screen & Touch UI)",
                purpose = "Enables hands-free WhatsApp Send button confirmation, screen reading, and UI taps/scrolls.",
                status = if (accessibilityEnabled) PermStatus.ENABLED else PermStatus.NOT_ENABLED,
                actionLabel = if (accessibilityEnabled) "Manage Accessibility" else "Enable Accessibility",
                onAction = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            ),
            PermissionItem(
                id = "background_service",
                title = "Hands-Free Background Service",
                purpose = "Keeps KALL listening with a foreground notification across home and lock screens.",
                status = when {
                    !micGranted -> PermStatus.PERMISSION_REQUIRED
                    handsFreeRunning -> PermStatus.ENABLED
                    else -> PermStatus.SETUP_INCOMPLETE
                },
                actionLabel = if (handsFreeRunning) "Stop Hands-Free Service" else "Start Hands-Free Service",
                onAction = {
                    if (handsFreeRunning) HandsFreeService.stop(this)
                    else if (micGranted) HandsFreeService.start(this)
                    else requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    binding.permissionCenterContainer.postDelayed({ renderPermissionCenter() }, 400)
                }
            ),
            PermissionItem(
                id = "battery",
                title = "Battery Optimization Exemption",
                purpose = "Prevents Android from aggressively suspending Hands-Free or LiveKit background audio.",
                status = if (batteryIgnored) PermStatus.ENABLED else PermStatus.SETUP_INCOMPLETE,
                actionLabel = if (batteryIgnored) "Battery Settings" else "Disable Battery Optimization",
                onAction = { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            ),
            PermissionItem(
                id = "camera",
                title = "Camera Permission",
                purpose = "Allows KALL to open the camera and verify camera hardware availability.",
                status = if (cameraGranted) PermStatus.ENABLED else PermStatus.PERMISSION_REQUIRED,
                actionLabel = if (cameraGranted) "Configure Camera" else "Enable Camera",
                onAction = {
                    if (!cameraGranted) requestPermissionLauncher.launch(Manifest.permission.CAMERA)
                    else openAppDetails()
                }
            ),
            PermissionItem(
                id = "bluetooth",
                title = "Bluetooth Permission",
                purpose = "Allows KALL to read Bluetooth status and assist with Bluetooth settings.",
                status = if (bluetoothGranted) PermStatus.ENABLED else PermStatus.PERMISSION_REQUIRED,
                actionLabel = if (bluetoothGranted) "Bluetooth Settings" else "Enable Bluetooth Permission",
                onAction = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !bluetoothGranted) {
                        requestPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    } else {
                        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    }
                }
            ),
            PermissionItem(
                id = "write_settings",
                title = "Modify System Settings",
                purpose = "Required to change screen brightness percentage and auto-rotate.",
                status = if (writeSettingsGranted) PermStatus.ENABLED else PermStatus.NOT_ENABLED,
                actionLabel = if (writeSettingsGranted) "Configure Write Settings" else "Grant System Settings",
                onAction = { app.deviceControlManager.openWriteSettingsPermission() }
            ),
            PermissionItem(
                id = "dnd",
                title = "Do Not Disturb Access",
                purpose = "Allows KALL to toggle Do Not Disturb and modify ringtone/alarm volume.",
                status = if (dndGranted) PermStatus.ENABLED else PermStatus.NOT_ENABLED,
                actionLabel = if (dndGranted) "Configure DND Access" else "Enable DND Access",
                onAction = { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
            ),
            PermissionItem(
                id = "notif_listener",
                title = "Notification Reader Access",
                purpose = "Allows KALL to read your active notifications aloud when asked.",
                status = if (notifListenerEnabled) PermStatus.ENABLED else PermStatus.NOT_ENABLED,
                actionLabel = if (notifListenerEnabled) "Manage Notification Access" else "Enable Notification Reader",
                onAction = { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            )
        )
    }

    private fun openAppDetails() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
        )
    }

    private fun saveSettings() {
        preferences.aiProvider = GeminiConstants.PROVIDER_LIVEKIT
        preferences.backendBaseUrl = binding.etBackendUrl.text?.toString()?.trim() ?: ""
        preferences.backendAuthToken = binding.etBackendAuthToken.text?.toString()?.trim() ?: ""
        preferences.liveKitRoomName = binding.etRoomName.text?.toString()?.trim() ?: GeminiConstants.DEFAULT_ROOM_NAME
        preferences.liveKitModel = binding.spinnerModel.selectedItem as? String ?: GeminiConstants.LIVEKIT_DEFAULT_MODEL
        preferences.liveKitVoice = binding.spinnerVoice.selectedItem as? String ?: "Aoede"
        preferences.personality = binding.spinnerPersonality.selectedItem as? String
            ?: GeminiConstants.PERSONALITY_ASSISTANT
        preferences.userName = binding.etUserName.text?.toString()?.trim() ?: ""
        preferences.youtubeApiKey = binding.etYouTubeApiKey.text?.toString()?.trim() ?: ""
        preferences.apiKey = binding.etApiKey.text?.toString()?.trim() ?: ""

        preferences.wakeWordSensitivity = (binding.seekSensitivity.progress + 10) / 100f
        preferences.ttsSpeechRate = 0.6f + (binding.seekSpeechRate.progress / 100f)
        preferences.isContinuousMode = binding.switchContinuousMode.isChecked
        preferences.isStartOnBoot = binding.switchStartOnBoot.isChecked
        preferences.isMemoryEnabled = binding.switchMemoryEnabled.isChecked
        preferences.isAutoLearnConsent = binding.switchAutoLearn.isChecked
        preferences.isWhatsAppConfirmRequired = binding.switchWhatsAppConfirm.isChecked

        Toast.makeText(this, "Settings saved successfully", Toast.LENGTH_SHORT).show()
        finish()
    }
}
