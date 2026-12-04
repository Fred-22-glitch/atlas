package com.alfredo.atlas.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.alfredo.atlas.R
import com.alfredo.atlas.context.HomeNetworkDetector
import com.alfredo.atlas.core.AtlasCommandAction
import com.alfredo.atlas.core.AtlasCommandProcessor
import com.alfredo.atlas.data.AtlasDbHelper
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskRepository
import com.alfredo.atlas.data.TaskStatus
import com.alfredo.atlas.databinding.ActivityMainBinding
import com.alfredo.atlas.databinding.ItemTaskBinding
import com.alfredo.atlas.llm.ModelStorageManager
import com.alfredo.atlas.llm.QwenModelPreset
import com.alfredo.atlas.service.AtlasForegroundService
import com.alfredo.atlas.service.AtlasNotifications
import com.alfredo.atlas.service.AtlasReminderScheduler
import com.alfredo.atlas.service.AtlasServiceState
import com.alfredo.atlas.service.ModelDownloadStateHolder
import com.alfredo.atlas.service.ModelDownloadUiState
import com.alfredo.atlas.voice.VoiceCaptureState
import com.alfredo.atlas.voice.VoiceIOController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var dbHelper: AtlasDbHelper
    private lateinit var taskRepository: TaskRepository
    private lateinit var homeNetworkDetector: HomeNetworkDetector
    private lateinit var modelStorageManager: ModelStorageManager
    private lateinit var voiceController: VoiceIOController
    private val commandProcessor = AtlasCommandProcessor()
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    private val modelPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                importModelUri(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySafeInsets()

        dbHelper = AtlasDbHelper(applicationContext)
        taskRepository = TaskRepository(dbHelper)
        homeNetworkDetector = HomeNetworkDetector(applicationContext)
        modelStorageManager = ModelStorageManager(applicationContext)
        voiceController = VoiceIOController(applicationContext) { state ->
            handleVoiceState(state)
        }

        AtlasNotifications.ensureChannels(applicationContext)

        binding.buttonOpenSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.buttonQuickActivate.setOnClickListener {
            activateAtlasInOneTap()
        }

        binding.buttonVoiceCenter.setOnClickListener {
            if (voiceController.isListening) {
                voiceController.stopListening()
            } else {
                startVoiceCaptureWithPermission()
            }
        }

        binding.buttonInstallAi.setOnClickListener {
            if (ModelDownloadStateHolder.state.value is ModelDownloadUiState.Downloading) {
                AtlasForegroundService.cancelModelDownload(this)
            } else {
                showInstallAiDialog()
            }
        }

        binding.buttonSaveTask.setOnClickListener {
            submitQuickInput()
        }

        binding.editQuickTask.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submitQuickInput()
                true
            } else {
                false
            }
        }

        observeModelDownloads()
        refreshUi()
        handleVoiceLaunchIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleVoiceLaunchIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            REQ_POST_NOTIFICATIONS -> {
                if (granted) {
                    completeOneTapActivation()
                } else {
                    binding.textAtlasReply.text = getString(R.string.feedback_notification_permission_needed)
                }
            }

            REQ_RECORD_AUDIO -> {
                if (granted) {
                    voiceController.startListening()
                } else {
                    binding.textAtlasReply.text = getString(R.string.feedback_mic_permission_needed)
                }
            }
        }
    }

    override fun onDestroy() {
        voiceController.release()
        uiScope.cancel()
        dbHelper.close()
        super.onDestroy()
    }

    private fun applySafeInsets() {
        val basePad = (20 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.mainContentRoot) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(basePad, basePad + bars.top, basePad, basePad + bars.bottom)
            insets
        }
    }

    private fun activateAtlasInOneTap() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQ_POST_NOTIFICATIONS
                )
                return
            }
        }
        completeOneTapActivation()
    }

    private fun completeOneTapActivation() {
        if (!homeNetworkDetector.hasSavedHomeSignature()) {
            homeNetworkDetector.saveCurrentWifiAsHome()
        }
        AtlasForegroundService.start(this)
        binding.textAtlasReply.text = "Atlas ativado em segundo plano. Pode falar comigo quando precisar."
        binding.root.postDelayed({ refreshUi() }, 300L)
    }

    private fun observeModelDownloads() {
        uiScope.launch {
            ModelDownloadStateHolder.state.collectLatest { state ->
                when (state) {
                    ModelDownloadUiState.Idle -> {
                        binding.progressAiDownload.visibility = View.GONE
                        binding.textAiProgress.visibility = View.GONE
                        refreshAiSection()
                    }

                    is ModelDownloadUiState.Downloading -> {
                        binding.containerInstallAi.visibility = View.VISIBLE
                        binding.progressAiDownload.visibility = View.VISIBLE
                        binding.textAiProgress.visibility = View.VISIBLE
                        binding.progressAiDownload.progress = state.percent
                        binding.buttonInstallAi.text = getString(R.string.button_cancel_download)
                        binding.buttonInstallAi.setTextColor(
                            ContextCompat.getColor(this@MainActivity, R.color.atlas_warning)
                        )
                        binding.textAiProgress.text = getString(
                            R.string.ai_downloading_format,
                            state.preset.displayName.substringBefore(" ("),
                            state.percent,
                            modelStorageManager.formatBytes(state.downloadedBytes),
                            modelStorageManager.formatBytes(state.totalBytes)
                        )
                    }

                    is ModelDownloadUiState.Completed -> {
                        binding.progressAiDownload.visibility = View.GONE
                        binding.textAiProgress.visibility = View.GONE
                        binding.textAtlasReply.text = getString(
                            R.string.ai_download_done,
                            state.fileName,
                            state.sizeLabel
                        )
                        ModelDownloadStateHolder.resetIfTerminal()
                        refreshUi()
                    }

                    is ModelDownloadUiState.Failed -> {
                        binding.progressAiDownload.visibility = View.GONE
                        binding.textAiProgress.visibility = View.GONE
                        binding.textAtlasReply.text = state.message
                        ModelDownloadStateHolder.resetIfTerminal()
                        refreshUi()
                    }
                }
            }
        }
    }

    private fun showInstallAiDialog() {
        val activeModel = modelStorageManager.getActiveModelFile()
        val options = mutableListOf(
            QwenModelPreset.QWEN_3B.displayName,
            QwenModelPreset.QWEN_1_5B.displayName,
            getString(R.string.ai_dialog_import_gguf)
        )
        if (activeModel != null) {
            options.add(getString(R.string.ai_dialog_remove_model))
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.ai_dialog_title)
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> AtlasForegroundService.startModelDownload(this, QwenModelPreset.QWEN_3B)
                    1 -> AtlasForegroundService.startModelDownload(this, QwenModelPreset.QWEN_1_5B)
                    2 -> modelPickerLauncher.launch(arrayOf("*/*"))
                    3 -> activeModel?.let { removeInstalledModel(it.name) }
                }
            }
            .setNegativeButton(R.string.updater_dialog_cancel, null)
            .show()
    }

    private fun removeInstalledModel(fileName: String) {
        uiScope.launch {
            withContext(Dispatchers.IO) {
                modelStorageManager.deleteModel(fileName)
            }
            binding.textAtlasReply.text = getString(R.string.ai_removed)
            refreshUi()
        }
    }

    private fun importModelUri(uri: Uri) {
        binding.buttonInstallAi.isEnabled = false
        binding.textAtlasReply.text = getString(R.string.feedback_importing_model)
        uiScope.launch {
            try {
                val importedFile = withContext(Dispatchers.IO) {
                    modelStorageManager.importModelFromUri(uri)
                }
                binding.textAtlasReply.text = getString(
                    R.string.feedback_model_imported,
                    importedFile.name,
                    modelStorageManager.formatSize(importedFile)
                )
                refreshUi()
            } catch (e: Exception) {
                binding.textAtlasReply.text = getString(
                    R.string.feedback_model_import_error,
                    e.message ?: "erro desconhecido"
                )
            } finally {
                binding.buttonInstallAi.isEnabled = true
            }
        }
    }

    private fun submitQuickInput() {
        val rawInput = binding.editQuickTask.text?.toString()?.trim().orEmpty()
        if (rawInput.isNotEmpty()) {
            handleUserCommand(rawInput, speakReply = false)
        }
    }

    private fun handleVoiceLaunchIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_START_VOICE_CAPTURE, false) == true) {
            intent.removeExtra(EXTRA_START_VOICE_CAPTURE)
            binding.root.post {
                startVoiceCaptureWithPermission()
            }
        }
    }

    private fun startVoiceCaptureWithPermission() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQ_RECORD_AUDIO
            )
            return
        }
        voiceController.startListening()
    }

    private fun handleVoiceState(state: VoiceCaptureState) {
        when (state) {
            VoiceCaptureState.Idle -> {
                setMicVisualState(listening = false)
            }

            VoiceCaptureState.Listening -> {
                setMicVisualState(listening = true)
                binding.textAtlasReply.text = getString(R.string.voice_status_listening)
            }

            is VoiceCaptureState.Partial -> {
                setMicVisualState(listening = true)
                binding.textAtlasReply.text = getString(R.string.voice_status_partial, state.text)
            }

            is VoiceCaptureState.Result -> {
                setMicVisualState(listening = false)
                handleUserCommand(state.text, speakReply = true)
            }

            is VoiceCaptureState.Error -> {
                setMicVisualState(listening = false)
                binding.textAtlasReply.text = state.message
            }
        }
    }

    private fun setMicVisualState(listening: Boolean) {
        binding.buttonVoiceCenter.setBackgroundResource(
            if (listening) R.drawable.bg_mic_circle_listening else R.drawable.bg_mic_circle
        )
        val scale = if (listening) 1.07f else 1.0f
        binding.buttonVoiceCenter.animate()
            .scaleX(scale)
            .scaleY(scale)
            .setDuration(180L)
            .start()

        binding.textVoicePrompt.text = getString(
            if (listening) R.string.button_voice_listening else R.string.button_voice_tap_to_speak
        )
    }

    private fun handleUserCommand(rawInput: String, speakReply: Boolean) {
        binding.buttonSaveTask.isEnabled = false
        uiScope.launch {
            try {
                val reply = withContext(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    val activeTasks = taskRepository.getActiveTasks()
                    when (val action = commandProcessor.process(rawInput, activeTasks, now)) {
                        is AtlasCommandAction.SpeakOnly -> action.spokenResponse

                        is AtlasCommandAction.CompleteTask -> {
                            AtlasReminderScheduler.cancel(applicationContext, action.task.id)
                            taskRepository.updateStatus(action.task.id, TaskStatus.DONE, null)
                            action.spokenResponse
                        }

                        is AtlasCommandAction.SnoozeTask -> {
                            taskRepository.updateStatus(
                                action.task.id,
                                TaskStatus.SNOOZED,
                                action.snoozedUntilMillis
                            )
                            AtlasReminderScheduler.schedule(
                                applicationContext,
                                action.task.id,
                                action.snoozedUntilMillis
                            )
                            action.spokenResponse
                        }

                        is AtlasCommandAction.InterruptTask -> {
                            AtlasReminderScheduler.cancel(applicationContext, action.task.id)
                            taskRepository.updateStatus(action.task.id, TaskStatus.INTERRUPTED, null)
                            action.spokenResponse
                        }

                        is AtlasCommandAction.CreateTask -> {
                            val newId = taskRepository.insert(action.taskToInsert)
                            action.scheduleAlarmAtMillis?.let { alarmAt ->
                                AtlasReminderScheduler.schedule(applicationContext, newId, alarmAt)
                            }
                            // Enriquecimento com Qwen local em segundo plano (sem atrasar escuta nem UI!)
                            if (action.shouldEnrichWithAi && modelStorageManager.getActiveModelFile() != null) {
                                runCatching {
                                    AtlasForegroundService.enqueueAiEnrichment(applicationContext, newId)
                                }
                            }
                            action.spokenResponse
                        }
                    }
                }

                binding.editQuickTask.text?.clear()
                binding.textAtlasReply.text = reply
                if (speakReply) {
                    voiceController.speak(reply)
                }
                refreshUi()
            } finally {
                binding.buttonSaveTask.isEnabled = true
            }
        }
    }

    private fun renderTaskList(tasks: List<Task>) {
        binding.textTasksHeader.text = getString(R.string.section_active_tasks_format, tasks.size)
        binding.containerTasks.removeAllViews()

        if (tasks.isEmpty()) {
            binding.textEmptyTasks.visibility = View.VISIBLE
            return
        }
        binding.textEmptyTasks.visibility = View.GONE

        val now = System.currentTimeMillis()
        for (task in tasks) {
            val itemBinding = ItemTaskBinding.inflate(layoutInflater, binding.containerTasks, false)
            itemBinding.cardTaskRoot.setBackgroundResource(
                if (task.status == TaskStatus.INTERRUPTED) {
                    R.drawable.bg_card_interrupted
                } else {
                    R.drawable.bg_card
                }
            )
            itemBinding.textTaskTitle.text = task.title
            itemBinding.textTaskMeta.text = formatTaskMeta(task, now)

            val nudge = task.nudgeText
            if (!nudge.isNullOrBlank()) {
                itemBinding.textTaskNudge.visibility = View.VISIBLE
                itemBinding.textTaskNudge.text = nudge
            } else {
                itemBinding.textTaskNudge.visibility = View.GONE
            }

            itemBinding.buttonTaskDone.setOnClickListener {
                updateTaskAction(task, TaskStatus.DONE, null, getString(R.string.task_marked_done, task.title))
            }
            itemBinding.buttonTaskSnooze.setOnClickListener {
                val target = System.currentTimeMillis() + SNOOZE_30M_MS
                updateTaskAction(task, TaskStatus.SNOOZED, target, getString(R.string.task_marked_snoozed, task.title))
            }
            itemBinding.buttonTaskInterrupt.setOnClickListener {
                updateTaskAction(task, TaskStatus.INTERRUPTED, null, getString(R.string.task_marked_interrupted, task.title))
            }
            itemBinding.buttonTaskDelete.setOnClickListener {
                deleteTask(task)
            }

            binding.containerTasks.addView(itemBinding.root)
        }
    }

    private fun formatTaskMeta(task: Task, nowMillis: Long): String {
        val parts = mutableListOf<String>()
        if (task.status == TaskStatus.INTERRUPTED) {
            parts.add("INTERROMPIDO")
        }
        parts.add(task.contextTag.dbValue)
        parts.add("urgência ${task.urgency}")
        val snoozedUntil = task.snoozedUntil
        if (snoozedUntil != null && snoozedUntil > nowMillis) {
            val hhmm = Instant.ofEpochMilli(snoozedUntil)
                .atZone(ZoneId.systemDefault())
                .format(timeFormatter)
            parts.add("alarme às $hhmm")
        } else {
            parts.add("janela inteligente")
        }
        return parts.joinToString(" • ")
    }

    private fun updateTaskAction(
        task: Task,
        newStatus: TaskStatus,
        snoozedUntil: Long?,
        feedbackText: String
    ) {
        uiScope.launch {
            withContext(Dispatchers.IO) {
                taskRepository.updateStatus(task.id, newStatus, snoozedUntil)
                if (newStatus == TaskStatus.SNOOZED && snoozedUntil != null) {
                    AtlasReminderScheduler.schedule(applicationContext, task.id, snoozedUntil)
                } else {
                    AtlasReminderScheduler.cancel(applicationContext, task.id)
                }
            }
            binding.textAtlasReply.text = feedbackText
            refreshUi()
        }
    }

    private fun deleteTask(task: Task) {
        uiScope.launch {
            withContext(Dispatchers.IO) {
                AtlasReminderScheduler.cancel(applicationContext, task.id)
                taskRepository.delete(task.id)
            }
            binding.textAtlasReply.text = getString(R.string.task_deleted, task.title)
            refreshUi()
        }
    }

    private fun refreshAiSection() {
        if (ModelDownloadStateHolder.state.value is ModelDownloadUiState.Downloading) return
        val activeModel = modelStorageManager.getActiveModelFile()
        if (activeModel != null) {
            binding.buttonInstallAi.text = getString(
                R.string.button_ai_installed_format,
                activeModel.name,
                modelStorageManager.formatSize(activeModel)
            )
            binding.buttonInstallAi.setTextColor(ContextCompat.getColor(this, R.color.atlas_success))
        } else {
            binding.buttonInstallAi.text = getString(R.string.button_install_ai)
            binding.buttonInstallAi.setTextColor(ContextCompat.getColor(this, R.color.atlas_accent))
        }
    }

    private fun refreshUi() {
        val running = AtlasServiceState.isRunning
        val isHome = homeNetworkDetector.isOnHomeWifi()

        binding.textLiveStatus.text = when {
            running && isHome -> getString(R.string.status_active_home)
            running -> getString(R.string.status_active_away)
            else -> getString(R.string.status_inactive)
        }
        binding.textLiveStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (running) R.color.atlas_success else R.color.atlas_text_secondary
            )
        )

        binding.cardSetupBanner.visibility = if (running) View.GONE else View.VISIBLE
        refreshAiSection()

        uiScope.launch {
            val activeTasks = withContext(Dispatchers.IO) {
                taskRepository.getActiveTasks()
            }
            renderTaskList(activeTasks)
        }
    }

    companion object {
        private const val REQ_POST_NOTIFICATIONS = 101
        private const val REQ_RECORD_AUDIO = 102
        private const val SNOOZE_30M_MS = 30L * 60_000L
        const val EXTRA_START_VOICE_CAPTURE = "extra_start_voice_capture"

        fun createVoiceCaptureIntent(context: Context): Intent {
            return Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_START_VOICE_CAPTURE, true)
            }
        }
    }
}
