package com.jarvis.assistant.ui.home

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.snackbar.Snackbar
import com.jarvis.assistant.R
import com.jarvis.assistant.data.model.ConversationState
import com.jarvis.assistant.databinding.ActivityMainBinding
import com.jarvis.assistant.receiver.KallDeviceAdminReceiver
import com.jarvis.assistant.service.HandsFreePhase
import com.jarvis.assistant.service.HandsFreeService
import com.jarvis.assistant.service.HandsFreeState
import com.jarvis.assistant.service.UiCommandEvent
import com.jarvis.assistant.ui.chat.ChatHistoryBottomSheet
import com.jarvis.assistant.ui.memory.MemoryActivity
import com.jarvis.assistant.ui.orb.OrbHelper
import com.jarvis.assistant.ui.settings.SettingsActivity
import com.jarvis.assistant.ui.youtube.YouTubeResultsBottomSheet
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private lateinit var orbHelper: OrbHelper
    private var pendingHandsFreeStart = false

    private val requestAudioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            if (pendingHandsFreeStart) {
                pendingHandsFreeStart = false
                startHandsFreeWithNotificationsCheck()
            } else {
                viewModel.toggleSession()
            }
        } else {
            pendingHandsFreeStart = false
            binding.switchHandsFree.isChecked = false
            Toast.makeText(
                this,
                "Microphone permission is required for voice conversation.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        HandsFreeService.start(this)
    }

    private val requestGenericPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        val msg = if (isGranted) "Permission granted. You can repeat your command." else "Permission denied."
        Snackbar.make(binding.root, msg, Snackbar.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLayout) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        setupOrb()
        setupListeners()
        observeViewModel()

        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (viewModel.isSessionOn.value || HandsFreeState.isServiceRunning.value) {
                    moveTaskToBack(true)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshSettings()
    }

    private fun setupOrb() {
        orbHelper = OrbHelper(binding.webViewOrb)
        orbHelper.setup()
    }

    private fun setupListeners() {
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnPowerSession.setOnClickListener {
            if (viewModel.isSessionOn.value ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED
            ) {
                viewModel.toggleSession()
            } else {
                requestAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        binding.btnMicMute.setOnClickListener { viewModel.toggleMicMute() }
        binding.tvViewHistory.setOnClickListener { showChatHistory() }
        binding.boxJarvisTitle.setOnClickListener { showChatHistory() }
        binding.tvViewMemory.setOnClickListener {
            startActivity(Intent(this, MemoryActivity::class.java))
        }

        binding.switchHandsFree.setOnCheckedChangeListener { buttonView, isChecked ->
            if (!buttonView.isPressed) return@setOnCheckedChangeListener
            if (isChecked) {
                viewModel.stopSessionIfActive()
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED
                ) {
                    startHandsFreeWithNotificationsCheck()
                } else {
                    pendingHandsFreeStart = true
                    requestAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            } else {
                HandsFreeService.stop(this)
            }
        }

        binding.btnPauseHandsFree.setOnClickListener {
            HandsFreeService.togglePause(this)
        }

        binding.btnSendCommand.setOnClickListener { submitQuickCommand() }
        binding.etQuickCommand.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitQuickCommand()
                true
            } else false
        }
    }

    private fun submitQuickCommand() {
        val text = binding.etQuickCommand.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) {
            binding.etQuickCommand.text?.clear()
            viewModel.executeTextCommand(text)
        }
    }

    private fun startHandsFreeWithNotificationsCheck() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            HandsFreeService.start(this)
        }
    }

    private fun showChatHistory() {
        ChatHistoryBottomSheet.newInstance().show(supportFragmentManager, ChatHistoryBottomSheet.TAG)
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.liveTime.collect { binding.tvLiveTime.text = it } }
                launch { viewModel.personalityName.collect { binding.tvPersonalityMode.text = it } }
                launch { viewModel.isSessionOn.collect { updatePowerButtonUi(it) } }
                launch { viewModel.isMicMuted.collect { updateMicMuteUi(it) } }
                launch { viewModel.conversationState.collect { updateConversationStateUi(it) } }
                launch { viewModel.audioLevel.collect { orbHelper.updateAudioLevel(it) } }
                launch { viewModel.connectionStatus.collect { updateConnectionStatusUi(it) } }
                launch { viewModel.agentStatus.collect { binding.tvAgentStatus.text = it } }
                launch {
                    viewModel.eventFlow.collect { message ->
                        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
                    }
                }
                launch {
                    HandsFreeState.isServiceRunning.collect { running ->
                        if (binding.switchHandsFree.isChecked != running) {
                            binding.switchHandsFree.isChecked = running
                        }
                        binding.btnPauseHandsFree.visibility = if (running) View.VISIBLE else View.GONE
                    }
                }
                launch {
                    HandsFreeState.phase.collect { phase ->
                        binding.tvWakeWordStatus.text = "Wake-word: ${phase.label}"
                        binding.tvWakeWordStatus.setTextColor(
                            ContextCompat.getColor(
                                this@MainActivity,
                                when (phase) {
                                    HandsFreePhase.STOPPED -> R.color.text_muted
                                    HandsFreePhase.PAUSED -> R.color.status_amber
                                    HandsFreePhase.SPEAKING -> R.color.neon_blue
                                    else -> R.color.status_green
                                }
                            )
                        )
                        binding.btnPauseHandsFree.text =
                            if (phase == HandsFreePhase.PAUSED) "Resume" else "Pause"
                    }
                }
                launch { HandsFreeState.lastRecognizedSpeech.collect { updateFeedbackBanner() } }
                launch { HandsFreeState.lastActionMessage.collect { updateFeedbackBanner() } }
                launch {
                    HandsFreeState.lastError.collect { err ->
                        if (!err.isNullOrBlank()) {
                            Snackbar.make(binding.root, err, Snackbar.LENGTH_LONG).show()
                        }
                    }
                }
                launch {
                    HandsFreeState.uiEvents.collect { event ->
                        when (event) {
                            is UiCommandEvent.ShowYouTubeResults -> {
                                YouTubeResultsBottomSheet.newInstance(event.query)
                                    .show(supportFragmentManager, YouTubeResultsBottomSheet.TAG)
                            }
                            is UiCommandEvent.RequestRuntimePermission -> {
                                requestGenericPermissionLauncher.launch(event.permission)
                            }
                            is UiCommandEvent.RequestDeviceAdmin -> {
                                showDeviceAdminPrompt(event.rationale)
                            }
                            is UiCommandEvent.ShowInfo -> {
                                Snackbar.make(binding.root, event.message, Snackbar.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun showDeviceAdminPrompt(rationale: String) {
        val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val comp = ComponentName(this, KallDeviceAdminReceiver::class.java)
        if (dpm.isAdminActive(comp)) return

        AlertDialog.Builder(this)
            .setTitle("Enable Screen Lock Admin")
            .setMessage("$rationale\n\nAndroid requires explicit Device Administrator activation so KALL can lock your screen immediately when requested.")
            .setPositiveButton("Activate") { _, _ ->
                val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                    putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, comp)
                    putExtra(
                        DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                        "Allow KALL to lock the screen when you say 'Lock my phone'."
                    )
                }
                startActivity(intent)
            }
            .setNegativeButton("Not Now", null)
            .show()
    }

    private fun updateFeedbackBanner() {
        val speech = HandsFreeState.lastRecognizedSpeech.value
        val action = HandsFreeState.lastActionMessage.value
        if (speech.isBlank() && action.isBlank()) {
            binding.tvHandsFreeFeedback.visibility = View.GONE
        } else {
            binding.tvHandsFreeFeedback.visibility = View.VISIBLE
            binding.tvHandsFreeFeedback.text = buildString {
                if (speech.isNotBlank()) append("Heard: \"$speech\"")
                if (speech.isNotBlank() && action.isNotBlank()) append("  •  ")
                if (action.isNotBlank()) append(action)
            }
        }
    }

    private fun updatePowerButtonUi(isOn: Boolean) {
        val tint = ContextCompat.getColor(this, if (isOn) R.color.primary_cyan else R.color.text_muted)
        binding.btnPowerSession.setBackgroundResource(
            if (isOn) R.drawable.bg_power_button else R.drawable.bg_power_button_off
        )
        binding.ivPowerIcon.imageTintList = ColorStateList.valueOf(tint)
        binding.tvPowerText.text = getString(if (isOn) R.string.btn_on else R.string.btn_off)
        binding.tvPowerText.setTextColor(tint)
    }

    private fun updateMicMuteUi(isMuted: Boolean) {
        binding.btnMicMute.setImageResource(if (isMuted) R.drawable.ic_mic_off else R.drawable.ic_mic)
        binding.btnMicMute.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (isMuted) R.color.status_red else R.color.primary_cyan)
        )
    }

    private fun updateConversationStateUi(state: ConversationState) {
        binding.tvConversationState.text = state.displayName
        val colorRes = when (state) {
            ConversationState.IDLE -> R.color.text_secondary
            ConversationState.LISTENING -> R.color.primary_cyan
            ConversationState.THINKING -> R.color.purple_glow
            ConversationState.SPEAKING -> R.color.neon_blue
        }
        binding.tvConversationState.setTextColor(ContextCompat.getColor(this, colorRes))
        orbHelper.updateState(state)
    }

    private fun updateConnectionStatusUi(status: String) {
        binding.tvConnectionStatus.text = status
        val dotColor = when {
            status.startsWith("LIVE") || status == "READY" -> ContextCompat.getColor(this, R.color.status_green)
            status.contains("CONNECT") || status.contains("FETCH") -> ContextCompat.getColor(this, R.color.status_amber)
            else -> ContextCompat.getColor(this, R.color.status_red)
        }
        binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(dotColor)
    }
}
