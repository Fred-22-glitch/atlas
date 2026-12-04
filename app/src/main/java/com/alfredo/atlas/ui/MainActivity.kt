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
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.alfredo.atlas.R
import com.alfredo.atlas.context.HomeNetworkDetector
import com.alfredo.atlas.data.AtlasDbHelper
import com.alfredo.atlas.data.RoutineSignalRepository
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskRepository
import com.alfredo.atlas.data.TaskStatus
import com.alfredo.atlas.databinding.ActivityMainBinding
import com.alfredo.atlas.databinding.ItemTaskBinding
import com.alfredo.atlas.llm.HybridTaskInputParser
import com.alfredo.atlas.llm.LocalPhoneModelRunner
import com.alfredo.atlas.llm.ModelStorageManager
import com.alfredo.atlas.llm.ParseOrigin
import com.alfredo.atlas.service.AtlasForegroundService
import com.alfredo.atlas.service.AtlasNotifications
import com.alfredo.atlas.service.AtlasServiceState
import com.alfredo.atlas.updater.GitHubAppUpdater
import com.alfredo.atlas.updater.GitHubReleaseInfo
import com.alfredo.atlas.updater.UpdateCheckResult
import com.alfredo.atlas.voice.VoiceCaptureState
import com.alfredo.atlas.voice.VoiceIOController
import com.alfredo.atlas.voice.VoiceResponseFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var dbHelper: AtlasDbHelper
    private lateinit var taskRepository: TaskRepository
    private lateinit var signalRepository: RoutineSignalRepository
    private lateinit var homeNetworkDetector: HomeNetworkDetector
    private lateinit var modelStorageManager: ModelStorageManager
    private lateinit var localModelRunner: LocalPhoneModelRunner
    private lateinit var taskParser: HybridTaskInputParser
    private lateinit var voiceController: VoiceIOController
    private lateinit var appUpdater: GitHubAppUpdater
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var aiDownloadJob: Job? = null
    private var settingsExpanded = false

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

        dbHelper = AtlasDbHelper(applicationContext)
        taskRepository = TaskRepository(dbHelper)
        signalRepository = RoutineSignalRepository(dbHelper)
        homeNetworkDetector = HomeNetworkDetector(applicationContext)
        modelStorageManager = ModelStorageManager(applicationContext)
        localModelRunner = LocalPhoneModelRunner(
            modelFileProvider = { modelStorageManager.getActiveModelFile() }
        )
        taskParser = HybridTaskInputParser(localRunner = localModelRunner)
        voiceController = VoiceIOController(applicationContext) { state ->
            handleVoiceState(state)
        }
        appUpdater = GitHubAppUpdater(applicationContext)

        AtlasNotifications.ensureChannels(applicationContext)

        binding.textSubtitle.text = getString(
            R.string.atlas_subtitle_version,
            appUpdater.getInstalledVersionName()
        )

        binding.buttonVoiceCenter.setOnClickListener {
            if (voiceController.isListening) {
                voiceController.stopListening()
            } else {
                startVoiceCaptureWithPermission()
            }
        }

        binding.buttonInstallAi.setOnClickListener {
            if (aiDownloadJob?.isActive == true) {
                aiDownloadJob?.cancel()
            } else {
                showInstallAiDialog()
            }
        }

        binding.buttonToggleSettings.setOnClickListener {
            settingsExpanded = !settingsExpanded
            binding.panelSettings.visibility = if (settingsExpanded) View.VISIBLE else View.GONE
            binding.buttonToggleSettings.text = getString(
                if (settingsExpanded) R.string.button_settings_hide else R.string.button_settings_toggle
            )
            refreshUi()
        }

        binding.buttonSaveTask.setOnClickListener {
            submitQuickInput()
        }

        binding.editQuickTask.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submitQuickInput()
                true
            } else {
                false
            }
        }

        binding.buttonToggleService.setOnClickListener {
            if (AtlasServiceState.isRunning) {
                AtlasForegroundService.stop(this)
                binding.root.postDelayed({ refreshUi() }, 250L)
            } else {
                ensureNotificationPermissionThen {
                    AtlasForegroundService.start(this)
                    binding.root.postDelayed({ refreshUi() }, 250L)
                }
            }
        }

        binding.buttonSetHomeWifi.setOnClickListener {
            val saved = homeNetworkDetector.saveCurrentWifiAsHome()
            if (saved != null) {
                binding.textFeedback.text = getString(R.string.feedback_home_wifi_saved, saved.summary())
            } else {
                binding.textFeedback.text = getString(R.string.feedback_home_wifi_error)
            }
            refreshUi()
        }

        binding.buttonEvaluateNudge.setOnClickListener {
            ensureNotificationPermissionThen {
                AtlasForegroundService.triggerEvaluation(this, bypassGlobalCooldown = true)
                binding.textFeedback.text = getString(R.string.feedback_evaluation_triggered)
                binding.root.postDelayed({ refreshUi() }, 400L)
            }
        }

        binding.buttonCheckUpdate.setOnClickListener {
            checkForGitHubUpdate()
        }

        binding.buttonConfigRepo.setOnClickListener {
            showConfigureRepoDialog()
        }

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
                    AtlasForegroundService.start(this)
                    binding.root.postDelayed({ refreshUi() }, 250L)
                } else {
                    binding.textFeedback.text = getString(R.string.feedback_notification_permission_needed)
                }
            }

            REQ_RECORD_AUDIO -> {
                if (granted) {
                    voiceController.startListening()
                } else {
                    binding.textFeedback.text = getString(R.string.feedback_mic_permission_needed)
                }
            }
        }
    }

    override fun onDestroy() {
        aiDownloadJob?.cancel()
        voiceController.release()
        localModelRunner.close()
        uiScope.cancel()
        dbHelper.close()
        super.onDestroy()
    }

    private fun showInstallAiDialog() {
        val activeModel = modelStorageManager.getActiveModelFile()
        val options = mutableListOf(
            getString(R.string.ai_dialog_download_qwen),
            getString(R.string.ai_dialog_import_gguf)
        )
        if (activeModel != null) {
            options.add(getString(R.string.ai_dialog_remove_model))
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.ai_dialog_title)
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> startQwen3BDownload()
                    1 -> modelPickerLauncher.launch(arrayOf("*/*"))
                    2 -> activeModel?.let { removeInstalledModel(it.name) }
                }
            }
            .setNegativeButton(R.string.updater_dialog_cancel, null)
            .show()
    }

    private fun startQwen3BDownload() {
        binding.progressAiDownload.visibility = View.VISIBLE
        binding.progressAiDownload.progress = 0
        binding.buttonInstallAi.text = getString(R.string.button_cancel_download)
        binding.textFeedback.text = getString(
            R.string.ai_downloading_format,
            0,
            "0 MB",
            modelStorageManager.formatBytes(ModelStorageManager.QWEN_3B_EXPECTED_BYTES)
        )

        aiDownloadJob = uiScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    localModelRunner.unloadNow()
                    modelStorageManager.downloadQwen3B { downloaded, total, percent ->
                        runOnUiThread {
                            binding.progressAiDownload.progress = percent
                            binding.textFeedback.text = getString(
                                R.string.ai_downloading_format,
                                percent,
                                modelStorageManager.formatBytes(downloaded),
                                modelStorageManager.formatBytes(total)
                            )
                        }
                    }
                }
                binding.textFeedback.text = getString(
                    R.string.ai_download_done,
                    modelStorageManager.formatSize(file)
                )
            } catch (_: CancellationException) {
                binding.textFeedback.text = getString(R.string.ai_download_cancelled)
            } catch (e: Exception) {
                binding.textFeedback.text = getString(
                    R.string.ai_download_error,
                    e.message ?: "verifique sua conexão"
                )
            } finally {
                aiDownloadJob = null
                binding.progressAiDownload.visibility = View.GONE
                refreshUi()
            }
        }
    }

    private fun removeInstalledModel(fileName: String) {
        uiScope.launch {
            withContext(Dispatchers.IO) {
                localModelRunner.unloadNow()
                modelStorageManager.deleteModel(fileName)
            }
            binding.textFeedback.text = getString(R.string.ai_removed)
            refreshUi()
        }
    }

    private fun submitQuickInput() {
        val rawInput = binding.editQuickTask.text?.toString()?.trim().orEmpty()
        if (rawInput.isNotEmpty()) {
            saveQuickTask(rawInput, speakConfirmation = false)
        }
    }

    private fun checkForGitHubUpdate() {
        binding.buttonCheckUpdate.isEnabled = false
        binding.textFeedback.text = getString(R.string.updater_checking, appUpdater.getRepository())

        uiScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    appUpdater.checkForUpdate()
                }
                when (result) {
                    is UpdateCheckResult.UpToDate -> {
                        binding.textFeedback.text = getString(R.string.updater_up_to_date, result.currentVersion)
                    }

                    is UpdateCheckResult.Error -> {
                        binding.textFeedback.text = result.message
                    }

                    is UpdateCheckResult.UpdateAvailable -> {
                        showUpdateAvailableDialog(result.release)
                    }
                }
            } finally {
                binding.buttonCheckUpdate.isEnabled = true
            }
        }
    }

    private fun showUpdateAvailableDialog(release: GitHubReleaseInfo) {
        val details = buildString {
            append(getString(R.string.updater_dialog_message, release.tagName, release.apkAssetName))
            if (!release.releaseNotes.isNullOrBlank()) {
                append("\n\n")
                append(release.releaseNotes.take(300))
            }
        }

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.updater_dialog_title, release.tagName))
            .setMessage(details)
            .setPositiveButton(R.string.updater_dialog_install) { _, _ ->
                downloadAndInstallRelease(release)
            }
            .setNegativeButton(R.string.updater_dialog_cancel, null)
            .show()
    }

    private fun downloadAndInstallRelease(release: GitHubReleaseInfo) {
        if (!appUpdater.canRequestPackageInstalls()) {
            binding.textFeedback.text = getString(R.string.updater_permission_needed)
            runCatching { startActivity(appUpdater.createUnknownSourcesSettingsIntent()) }
            return
        }

        binding.buttonCheckUpdate.isEnabled = false
        binding.textFeedback.text = getString(R.string.updater_downloading, 0)

        uiScope.launch {
            try {
                val apkFile = withContext(Dispatchers.IO) {
                    appUpdater.downloadApk(release) { pct ->
                        runOnUiThread {
                            binding.textFeedback.text = getString(R.string.updater_downloading, pct)
                        }
                    }
                }
                startActivity(appUpdater.createInstallIntent(apkFile))
            } catch (e: Exception) {
                binding.textFeedback.text = getString(
                    R.string.updater_download_error,
                    e.message ?: "erro desconhecido"
                )
            } finally {
                binding.buttonCheckUpdate.isEnabled = true
            }
        }
    }

    private fun showConfigureRepoDialog() {
        val input = EditText(this).apply {
            setText(appUpdater.getRepository())
            setSingleLine(true)
            setPadding(40, 28, 40, 28)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.updater_repo_dialog_title)
            .setView(input)
            .setPositiveButton(R.string.save_task_button) { _, _ ->
                val value = input.text?.toString()?.trim().orEmpty()
                if (appUpdater.setRepository(value)) {
                    binding.textFeedback.text = getString(R.string.updater_repo_saved, value)
                    refreshUi()
                } else {
                    binding.textFeedback.text = getString(R.string.updater_repo_invalid)
                }
            }
            .setNegativeButton(R.string.updater_dialog_cancel, null)
            .show()
    }

    private fun importModelUri(uri: Uri) {
        binding.buttonInstallAi.isEnabled = false
        binding.textFeedback.text = getString(R.string.feedback_importing_model)
        uiScope.launch {
            try {
                val importedFile = withContext(Dispatchers.IO) {
                    localModelRunner.unloadNow()
                    modelStorageManager.importModelFromUri(uri)
                }
                binding.textFeedback.text = getString(
                    R.string.feedback_model_imported,
                    importedFile.name,
                    modelStorageManager.formatSize(importedFile)
                )
                refreshUi()
            } catch (e: Exception) {
                binding.textFeedback.text = getString(
                    R.string.feedback_model_import_error,
                    e.message ?: "erro desconhecido"
                )
            } finally {
                binding.buttonInstallAi.isEnabled = true
            }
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
                binding.textFeedback.text = getString(R.string.voice_status_listening)
            }

            is VoiceCaptureState.Partial -> {
                setMicVisualState(listening = true)
                binding.textFeedback.text = getString(R.string.voice_status_partial, state.text)
            }

            is VoiceCaptureState.Result -> {
                setMicVisualState(listening = false)
                saveQuickTask(state.text, speakConfirmation = true)
            }

            is VoiceCaptureState.Error -> {
                setMicVisualState(listening = false)
                binding.textFeedback.text = state.message
            }
        }
    }

    private fun setMicVisualState(listening: Boolean) {
        binding.buttonVoiceCenter.setBackgroundResource(
            if (listening) R.drawable.bg_mic_circle_listening else R.drawable.bg_mic_circle
        )
        binding.textVoicePrompt.text = getString(
            if (listening) R.string.button_voice_listening else R.string.button_voice_tap_to_speak
        )
    }

    private fun ensureNotificationPermissionThen(action: () -> Unit) {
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
        action()
    }

    private fun saveQuickTask(rawInput: String, speakConfirmation: Boolean) {
        binding.buttonSaveTask.isEnabled = false
        uiScope.launch {
            try {
                val (result, savedTask) = withContext(Dispatchers.IO) {
                    val parsedResult = taskParser.parseDetailed(rawInput)
                    val task = parsedResult.draft.toTask(System.currentTimeMillis())
                    val id = taskRepository.insert(task)
                    parsedResult to task.copy(id = id)
                }
                binding.editQuickTask.text?.clear()
                val confirmation = VoiceResponseFormatter.formatConfirmation(result.draft, savedTask)
                val originLabel = getString(
                    if (result.origin == ParseOrigin.LOCAL_QWEN) {
                        R.string.origin_qwen
                    } else {
                        R.string.origin_fallback
                    }
                )
                binding.textFeedback.text = if (speakConfirmation) {
                    "$confirmation [$originLabel]"
                } else {
                    getString(
                        R.string.task_saved_format,
                        savedTask.contextTag.dbValue,
                        savedTask.urgency,
                        savedTask.title,
                        originLabel
                    )
                }
                if (speakConfirmation) {
                    voiceController.speak(confirmation)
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
                updateTaskAction(
                    task,
                    TaskStatus.SNOOZED,
                    System.currentTimeMillis() + SNOOZE_30M_MS,
                    getString(R.string.task_marked_snoozed, task.title)
                )
            }
            itemBinding.buttonTaskInterrupt.setOnClickListener {
                updateTaskAction(
                    task,
                    TaskStatus.INTERRUPTED,
                    null,
                    getString(R.string.task_marked_interrupted, task.title)
                )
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
            parts.add("lembrar a partir de $hhmm")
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
            }
            binding.textFeedback.text = feedbackText
            refreshUi()
        }
    }

    private fun deleteTask(task: Task) {
        uiScope.launch {
            withContext(Dispatchers.IO) {
                taskRepository.delete(task.id)
            }
            binding.textFeedback.text = getString(R.string.task_deleted, task.title)
            refreshUi()
        }
    }

    private fun refreshUi() {
        val running = AtlasServiceState.isRunning
        binding.textServiceStatus.text = getString(
            if (running) R.string.service_status_running else R.string.service_status_stopped
        )
        binding.buttonToggleService.text = getString(
            if (running) R.string.button_stop_service else R.string.button_start_service
        )

        val savedFingerprint = homeNetworkDetector.getSavedHomeFingerprint()
        binding.textWifiStatus.text = when {
            savedFingerprint == null -> getString(R.string.wifi_status_not_configured)
            homeNetworkDetector.isOnHomeWifi() ->
                getString(R.string.wifi_status_home, savedFingerprint.summary())
            else ->
                getString(R.string.wifi_status_away, savedFingerprint.summary())
        }

        val activeModel = modelStorageManager.getActiveModelFile()
        if (aiDownloadJob?.isActive != true) {
            binding.buttonInstallAi.text = if (activeModel != null) {
                getString(
                    R.string.button_ai_installed_format,
                    activeModel.name,
                    modelStorageManager.formatSize(activeModel)
                )
            } else {
                getString(R.string.button_install_ai)
            }
            binding.buttonInstallAi.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (activeModel != null) R.color.atlas_success else R.color.atlas_accent
                )
            )
        }

        binding.textModelStatus.text = when {
            !localModelRunner.isNativeAvailable -> getString(R.string.model_status_native_missing)
            activeModel == null -> getString(R.string.model_status_none)
            else -> getString(
                R.string.model_status_ready,
                activeModel.name,
                modelStorageManager.formatSize(activeModel)
            )
        }

        binding.textVoiceStatus.text = getString(R.string.voice_status_format, voiceController.activeVoiceName)
        binding.textUpdaterRepo.text = getString(R.string.updater_repo_format, appUpdater.getRepository())

        uiScope.launch {
            val (activeTasks, totalSignals) = withContext(Dispatchers.IO) {
                taskRepository.getActiveTasks() to signalRepository.countAll()
            }
            renderTaskList(activeTasks)
            binding.textCounts.text = getString(
                R.string.phase1_counts_format,
                activeTasks.size,
                totalSignals
            )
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
