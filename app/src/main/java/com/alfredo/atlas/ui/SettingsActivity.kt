package com.alfredo.atlas.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.View
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.alfredo.atlas.R
import com.alfredo.atlas.context.HomeNetworkDetector
import com.alfredo.atlas.data.AtlasDbHelper
import com.alfredo.atlas.data.RoutineSignalRepository
import com.alfredo.atlas.data.TaskRepository
import com.alfredo.atlas.databinding.ActivitySettingsBinding
import com.alfredo.atlas.llm.LlamaNativeBridge
import com.alfredo.atlas.llm.ModelStorageManager
import com.alfredo.atlas.llm.QwenModelPreset
import com.alfredo.atlas.service.AtlasForegroundService
import com.alfredo.atlas.service.AtlasServiceState
import com.alfredo.atlas.service.ModelDownloadStateHolder
import com.alfredo.atlas.service.ModelDownloadUiState
import com.alfredo.atlas.updater.GitHubAppUpdater
import com.alfredo.atlas.updater.GitHubReleaseInfo
import com.alfredo.atlas.updater.UpdateCheckResult
import com.alfredo.atlas.voice.VoiceIOController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var dbHelper: AtlasDbHelper
    private lateinit var taskRepository: TaskRepository
    private lateinit var signalRepository: RoutineSignalRepository
    private lateinit var homeNetworkDetector: HomeNetworkDetector
    private lateinit var modelStorageManager: ModelStorageManager
    private lateinit var appUpdater: GitHubAppUpdater
    private lateinit var voiceController: VoiceIOController
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val modelPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                importModelUri(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySafeInsets()

        dbHelper = AtlasDbHelper(applicationContext)
        taskRepository = TaskRepository(dbHelper)
        signalRepository = RoutineSignalRepository(dbHelper)
        homeNetworkDetector = HomeNetworkDetector(applicationContext)
        modelStorageManager = ModelStorageManager(applicationContext)
        appUpdater = GitHubAppUpdater(applicationContext)
        voiceController = VoiceIOController(applicationContext)

        binding.buttonBack.setOnClickListener { finish() }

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
            binding.textSettingsFeedback.text = if (saved != null) {
                getString(R.string.feedback_home_wifi_saved, saved.summary())
            } else {
                getString(R.string.feedback_home_wifi_error)
            }
            refreshUi()
        }

        binding.buttonEvaluateNudge.setOnClickListener {
            ensureNotificationPermissionThen {
                AtlasForegroundService.triggerEvaluation(this, bypassGlobalCooldown = true)
                binding.textSettingsFeedback.text = getString(R.string.feedback_evaluation_triggered)
                binding.root.postDelayed({ refreshUi() }, 400L)
            }
        }

        binding.buttonChooseVoice.setOnClickListener {
            showVoicePickerDialog()
        }

        binding.buttonInstallTtsVoices.setOnClickListener {
            openAndroidTtsVoiceSettings()
        }

        binding.buttonManageAi.setOnClickListener {
            if (ModelDownloadStateHolder.state.value is ModelDownloadUiState.Downloading) {
                AtlasForegroundService.cancelModelDownload(this)
            } else {
                showManageAiDialog()
            }
        }

        binding.buttonCheckUpdate.setOnClickListener {
            checkForGitHubUpdate()
        }

        binding.buttonConfigRepo.setOnClickListener {
            showConfigureRepoDialog()
        }

        observeModelDownloads()
        refreshUi()
        binding.root.postDelayed({ refreshUi() }, 600L)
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
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (granted) {
                AtlasForegroundService.start(this)
                binding.root.postDelayed({ refreshUi() }, 250L)
            } else {
                binding.textSettingsFeedback.text = getString(R.string.feedback_notification_permission_needed)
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
        ViewCompat.setOnApplyWindowInsetsListener(binding.settingsContentRoot) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(basePad, basePad + bars.top, basePad, basePad + bars.bottom)
            insets
        }
    }

    private fun showVoicePickerDialog() {
        val voices = voiceController.listPtBrVoices()
        if (voices.isEmpty()) {
            binding.textSettingsFeedback.text = getString(R.string.voice_picker_empty)
            return
        }
        val labels = voices.map { it.displayLabel }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.voice_picker_title)
            .setItems(labels) { _, which ->
                val chosen = voices[which]
                if (voiceController.selectVoiceByName(chosen.name, speakSample = true)) {
                    binding.textSettingsFeedback.text =
                        getString(R.string.voice_selected_feedback, chosen.name)
                    refreshUi()
                }
            }
            .setNegativeButton(R.string.updater_dialog_cancel, null)
            .show()
    }

    private fun openAndroidTtsVoiceSettings() {
        val installIntent = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
        val settingsIntent = Intent("com.android.settings.TTS_SETTINGS")
        runCatching { startActivity(installIntent) }
            .onFailure {
                runCatching { startActivity(settingsIntent) }
                    .onFailure {
                        binding.textSettingsFeedback.text =
                            "Abra Configurações > Acessibilidade > Conversão de texto em voz no aparelho."
                    }
            }
    }

    private fun observeModelDownloads() {
        uiScope.launch {
            ModelDownloadStateHolder.state.collectLatest { state ->
                when (state) {
                    ModelDownloadUiState.Idle -> {
                        binding.progressAiSettings.visibility = View.GONE
                        refreshUi()
                    }

                    is ModelDownloadUiState.Downloading -> {
                        binding.progressAiSettings.visibility = View.VISIBLE
                        binding.progressAiSettings.progress = state.percent
                        binding.buttonManageAi.text = getString(R.string.button_cancel_download)
                        binding.textModelStatus.text = getString(
                            R.string.ai_downloading_format,
                            state.preset.displayName.substringBefore(" ("),
                            state.percent,
                            modelStorageManager.formatBytes(state.downloadedBytes),
                            modelStorageManager.formatBytes(state.totalBytes)
                        )
                    }

                    is ModelDownloadUiState.Completed -> {
                        binding.progressAiSettings.visibility = View.GONE
                        binding.textSettingsFeedback.text = getString(
                            R.string.ai_download_done,
                            state.fileName,
                            state.sizeLabel
                        )
                        ModelDownloadStateHolder.resetIfTerminal()
                        refreshUi()
                    }

                    is ModelDownloadUiState.Failed -> {
                        binding.progressAiSettings.visibility = View.GONE
                        binding.textSettingsFeedback.text = state.message
                        ModelDownloadStateHolder.resetIfTerminal()
                        refreshUi()
                    }
                }
            }
        }
    }

    private fun showManageAiDialog() {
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
            binding.textSettingsFeedback.text = getString(R.string.ai_removed)
            refreshUi()
        }
    }

    private fun importModelUri(uri: Uri) {
        binding.buttonManageAi.isEnabled = false
        binding.textSettingsFeedback.text = getString(R.string.feedback_importing_model)
        uiScope.launch {
            try {
                val importedFile = withContext(Dispatchers.IO) {
                    modelStorageManager.importModelFromUri(uri)
                }
                binding.textSettingsFeedback.text = getString(
                    R.string.feedback_model_imported,
                    importedFile.name,
                    modelStorageManager.formatSize(importedFile)
                )
                refreshUi()
            } catch (e: Exception) {
                binding.textSettingsFeedback.text = getString(
                    R.string.feedback_model_import_error,
                    e.message ?: "erro desconhecido"
                )
            } finally {
                binding.buttonManageAi.isEnabled = true
            }
        }
    }

    private fun checkForGitHubUpdate() {
        binding.buttonCheckUpdate.isEnabled = false
        binding.textSettingsFeedback.text = getString(R.string.updater_checking, appUpdater.getRepository())

        uiScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    appUpdater.checkForUpdate()
                }
                when (result) {
                    is UpdateCheckResult.UpToDate -> {
                        binding.textSettingsFeedback.text =
                            getString(R.string.updater_up_to_date, result.currentVersion)
                    }

                    is UpdateCheckResult.Error -> {
                        binding.textSettingsFeedback.text = result.message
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
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.updater_dialog_title, release.tagName))
            .setMessage(getString(R.string.updater_dialog_message, release.tagName, release.apkAssetName))
            .setPositiveButton(R.string.updater_dialog_install) { _, _ ->
                downloadAndInstallRelease(release)
            }
            .setNegativeButton(R.string.updater_dialog_cancel, null)
            .show()
    }

    private fun downloadAndInstallRelease(release: GitHubReleaseInfo) {
        if (!appUpdater.canRequestPackageInstalls()) {
            binding.textSettingsFeedback.text = getString(R.string.updater_permission_needed)
            runCatching { startActivity(appUpdater.createUnknownSourcesSettingsIntent()) }
            return
        }

        binding.buttonCheckUpdate.isEnabled = false
        binding.textSettingsFeedback.text = getString(R.string.updater_downloading, 0)

        uiScope.launch {
            try {
                val apkFile = withContext(Dispatchers.IO) {
                    appUpdater.downloadApk(release) { pct ->
                        runOnUiThread {
                            binding.textSettingsFeedback.text = getString(R.string.updater_downloading, pct)
                        }
                    }
                }
                startActivity(appUpdater.createInstallIntent(apkFile))
            } catch (e: Exception) {
                binding.textSettingsFeedback.text = getString(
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
                    binding.textSettingsFeedback.text = getString(R.string.updater_repo_saved, value)
                    refreshUi()
                } else {
                    binding.textSettingsFeedback.text = getString(R.string.updater_repo_invalid)
                }
            }
            .setNegativeButton(R.string.updater_dialog_cancel, null)
            .show()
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

        binding.textVoiceStatus.text = getString(R.string.voice_status_format, voiceController.activeVoiceName)

        if (ModelDownloadStateHolder.state.value !is ModelDownloadUiState.Downloading) {
            val activeModel = modelStorageManager.getActiveModelFile()
            binding.textModelStatus.text = when {
                !LlamaNativeBridge.isAvailable -> getString(R.string.model_status_native_missing)
                activeModel == null -> getString(R.string.model_status_none)
                else -> getString(
                    R.string.model_status_ready,
                    activeModel.name,
                    modelStorageManager.formatSize(activeModel)
                )
            }
            binding.buttonManageAi.text = if (activeModel != null) {
                getString(
                    R.string.button_ai_installed_format,
                    activeModel.name,
                    modelStorageManager.formatSize(activeModel)
                )
            } else {
                getString(R.string.button_install_ai)
            }
        }

        binding.textUpdaterRepo.text = getString(
            R.string.updater_repo_format,
            appUpdater.getRepository(),
            appUpdater.getInstalledVersionName()
        )

        uiScope.launch {
            val (activeTasks, totalSignals) = withContext(Dispatchers.IO) {
                taskRepository.countActiveTasks() to signalRepository.countAll()
            }
            binding.textCounts.text = getString(
                R.string.phase1_counts_format,
                activeTasks,
                totalSignals
            )
        }
    }

    companion object {
        private const val REQ_POST_NOTIFICATIONS = 101
    }
}
