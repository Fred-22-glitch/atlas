package com.alfredo.atlas.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.alfredo.atlas.ai.AiBackendMode
import com.alfredo.atlas.ai.AtlasConversationEngine
import com.alfredo.atlas.ai.RemoteAiClient
import com.alfredo.atlas.context.HomeNetworkDetector
import com.alfredo.atlas.data.AtlasDbHelper
import com.alfredo.atlas.data.ChatMessage
import com.alfredo.atlas.data.ChatRepository
import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskRepository
import com.alfredo.atlas.data.TaskStatus
import com.alfredo.atlas.diagnostics.AtlasLogger
import com.alfredo.atlas.diagnostics.AtlasSelfTester
import com.alfredo.atlas.diagnostics.LogCategory
import com.alfredo.atlas.diagnostics.SelfTestItem
import com.alfredo.atlas.llm.LlamaNativeBridge
import com.alfredo.atlas.llm.LocalPhoneModelRunner
import com.alfredo.atlas.llm.ModelStorageManager
import com.alfredo.atlas.llm.QwenModelPreset
import com.alfredo.atlas.service.AtlasForegroundService
import com.alfredo.atlas.service.AtlasNotifications
import com.alfredo.atlas.service.AtlasReminderScheduler
import com.alfredo.atlas.service.AtlasServiceState
import com.alfredo.atlas.service.ModelDownloadStateHolder
import com.alfredo.atlas.service.ModelDownloadUiState
import com.alfredo.atlas.ui.screens.AgendaScreen
import com.alfredo.atlas.ui.screens.ConversationScreen
import com.alfredo.atlas.ui.screens.SystemAndLogsScreen
import com.alfredo.atlas.ui.theme.AtlasBg
import com.alfredo.atlas.ui.theme.AtlasPrimary
import com.alfredo.atlas.ui.theme.AtlasSurface
import com.alfredo.atlas.ui.theme.AtlasSurfaceHigh
import com.alfredo.atlas.ui.theme.AtlasTextPrimary
import com.alfredo.atlas.ui.theme.AtlasTextSecondary
import com.alfredo.atlas.ui.theme.AtlasTheme
import com.alfredo.atlas.updater.GitHubAppUpdater
import com.alfredo.atlas.updater.GitHubReleaseInfo
import com.alfredo.atlas.updater.UpdateCheckResult
import com.alfredo.atlas.voice.VoiceCaptureState
import com.alfredo.atlas.voice.VoiceIOController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var dbHelper: AtlasDbHelper
    private lateinit var taskRepository: TaskRepository
    private lateinit var chatRepository: ChatRepository
    private lateinit var homeNetworkDetector: HomeNetworkDetector
    private lateinit var modelStorageManager: ModelStorageManager
    private lateinit var localModelRunner: LocalPhoneModelRunner
    private lateinit var remoteAiClient: RemoteAiClient
    private lateinit var conversationEngine: AtlasConversationEngine
    private lateinit var voiceController: VoiceIOController
    private lateinit var appUpdater: GitHubAppUpdater

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    // Estados reativos do Compose
    private var chatMessagesState by mutableStateOf<List<ChatMessage>>(emptyList())
    private var activeTasksState by mutableStateOf<List<Task>>(emptyList())
    private var quickRepliesState by mutableStateOf(
        listOf("Como está meu dia?", "Preciso ir na academia hoje", "Lembra do servidor em casa")
    )
    private var isListeningState by mutableStateOf(false)
    private var isProcessingTurnState by mutableStateOf(false)
    private var partialTranscriptState by mutableStateOf("")
    private var isServiceRunningState by mutableStateOf(false)
    private var isHomeWifiState by mutableStateOf(false)
    private var wifiStatusTextState by mutableStateOf("Wi-Fi de casa: Não configurado")
    private var modelStatusTextState by mutableStateOf("Modelo: Não instalado")
    private var activeBrainLabelState by mutableStateOf("Diálogo Contextual")
    private var hasInstalledModelState by mutableStateOf(false)
    private var activeVoiceNameState by mutableStateOf("pt-BR")
    private var autoFollowUpState by mutableStateOf(true)
    private var aiModeState by mutableStateOf(AiBackendMode.AUTO)
    private var ollamaUrlState by mutableStateOf(RemoteAiClient.DEFAULT_OLLAMA_URL)
    private var ollamaModelState by mutableStateOf(RemoteAiClient.DEFAULT_OLLAMA_MODEL)
    private var geminiKeyState by mutableStateOf("")
    private var updaterRepoState by mutableStateOf(GitHubAppUpdater.DEFAULT_REPOSITORY)
    private var systemBannerMessageState by mutableStateOf("")
    private var selfTestResultsState by mutableStateOf<List<SelfTestItem>>(emptyList())
    private var isRunningSelfTestState by mutableStateOf(false)

    private val modelPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                importModelFromUri(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        AtlasLogger.init(applicationContext)
        AtlasNotifications.ensureChannels(applicationContext)

        dbHelper = AtlasDbHelper(applicationContext)
        taskRepository = TaskRepository(dbHelper)
        chatRepository = ChatRepository(dbHelper)
        homeNetworkDetector = HomeNetworkDetector(applicationContext)
        modelStorageManager = ModelStorageManager(applicationContext)
        localModelRunner = LocalPhoneModelRunner(
            modelFileProvider = { modelStorageManager.getActiveModelFile() }
        )
        remoteAiClient = RemoteAiClient(applicationContext)
        conversationEngine = AtlasConversationEngine(
            taskRepository = taskRepository,
            chatRepository = chatRepository,
            localRunner = localModelRunner,
            remoteClient = remoteAiClient
        )
        voiceController = VoiceIOController(applicationContext) { state ->
            handleVoiceState(state)
        }
        appUpdater = GitHubAppUpdater(applicationContext)

        setContent {
            AtlasTheme {
                var selectedTab by rememberSaveable { mutableIntStateOf(0) }
                val rmsLevel by voiceController.rmsLevel.collectAsState()
                val isSpeaking by voiceController.isSpeaking.collectAsState()
                val downloadState by ModelDownloadStateHolder.state.collectAsState()
                val logEntries by AtlasLogger.entries.collectAsState()

                Scaffold(
                    containerColor = AtlasBg,
                    bottomBar = {
                        NavigationBar(
                            containerColor = AtlasSurface
                        ) {
                            NavigationBarItem(
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 },
                                icon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null) },
                                label = { Text("Atlas") },
                                colors = navColors()
                            )
                            NavigationBarItem(
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 },
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            if (activeTasksState.isNotEmpty()) {
                                                Badge { Text(activeTasksState.size.toString()) }
                                            }
                                        }
                                    ) {
                                        Icon(Icons.Rounded.CalendarMonth, contentDescription = null)
                                    }
                                },
                                label = { Text("Agenda") },
                                colors = navColors()
                            )
                            NavigationBarItem(
                                selected = selectedTab == 2,
                                onClick = { selectedTab = 2 },
                                icon = { Icon(Icons.Rounded.Terminal, contentDescription = null) },
                                label = { Text("Sistema & Logs") },
                                colors = navColors()
                            )
                        }
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        when (selectedTab) {
                            0 -> ConversationScreen(
                                messages = chatMessagesState,
                                isServiceRunning = isServiceRunningState,
                                isHomeWifi = isHomeWifiState,
                                activeBrainLabel = activeBrainLabelState,
                                hasInstalledAiModel = hasInstalledModelState,
                                downloadState = downloadState,
                                isListening = isListeningState,
                                isSpeaking = isSpeaking,
                                isProcessingTurn = isProcessingTurnState,
                                partialTranscript = partialTranscriptState,
                                rmsLevel = rmsLevel,
                                quickReplies = quickRepliesState,
                                onQuickActivateService = { activateServiceInOneTap() },
                                onOrbClick = { handleOrbTap(isSpeaking) },
                                onSendMessage = { text, fromVoice -> processUserTurn(text, fromVoice) },
                                onInstallAiClick = { showManageLocalAiDialog() },
                                onCancelDownloadClick = { AtlasForegroundService.cancelModelDownload(this@MainActivity) },
                                onClearChat = { clearChatHistory() }
                            )

                            1 -> AgendaScreen(
                                tasks = activeTasksState,
                                onMarkDone = { updateTaskStatus(it, TaskStatus.DONE, null) },
                                onSnooze30m = {
                                    updateTaskStatus(it, TaskStatus.SNOOZED, System.currentTimeMillis() + SNOOZE_30M_MS)
                                },
                                onMarkInterrupted = { updateTaskStatus(it, TaskStatus.INTERRUPTED, null) },
                                onSetExactTime = { task, hour, min -> setExactTaskTime(task, hour, min) },
                                onClearFixedTime = { clearTaskFixedTime(it) },
                                onCycleContext = { cycleTaskContext(it) },
                                onDelete = { deleteTask(it) }
                            )

                            2 -> SystemAndLogsScreen(
                                logEntries = logEntries,
                                selfTestResults = selfTestResultsState,
                                isRunningSelfTest = isRunningSelfTestState,
                                isServiceRunning = isServiceRunningState,
                                wifiStatusText = wifiStatusTextState,
                                modelStatusText = modelStatusTextState,
                                downloadState = downloadState,
                                activeVoiceName = activeVoiceNameState,
                                autoFollowUpEnabled = autoFollowUpState,
                                aiMode = aiModeState,
                                ollamaUrl = ollamaUrlState,
                                ollamaModel = ollamaModelState,
                                geminiKey = geminiKeyState,
                                updaterRepo = updaterRepoState,
                                installedVersion = appUpdater.getInstalledVersionName(),
                                statusBannerMessage = systemBannerMessageState,
                                onRunSelfTest = { runDeviceSelfTests() },
                                onToggleService = { togglePassiveService() },
                                onSaveHomeWifi = { saveCurrentWifiAsHome() },
                                onTestNudgeNow = { triggerNudgeNow() },
                                onToggleAutoFollowUp = { enabled ->
                                    voiceController.autoFollowUpEnabled = enabled
                                    autoFollowUpState = enabled
                                },
                                onPickVoice = { showVoicePickerDialog() },
                                onInstallAndroidVoices = { openAndroidTtsSettings() },
                                onManageLocalAi = {
                                    if (downloadState is ModelDownloadUiState.Downloading) {
                                        AtlasForegroundService.cancelModelDownload(this@MainActivity)
                                    } else {
                                        showManageLocalAiDialog()
                                    }
                                },
                                onSaveRemoteAiConfig = { mode, url, model, key ->
                                    remoteAiClient.mode = mode
                                    remoteAiClient.ollamaBaseUrl = url
                                    remoteAiClient.ollamaModel = model
                                    remoteAiClient.geminiApiKey = key
                                    systemBannerMessageState = "Configuração de IA atualizada: ${mode.label}"
                                    refreshStateFromStorage()
                                },
                                onCheckUpdate = { checkForGitHubUpdate() },
                                onSaveRepo = { slug ->
                                    if (appUpdater.setRepository(slug)) {
                                        updaterRepoState = appUpdater.getRepository()
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }

        refreshStateFromStorage()
        uiScope.launch {
            ModelDownloadStateHolder.state.collect { state ->
                if (state is ModelDownloadUiState.Completed) {
                    systemBannerMessageState = "Modelo instalado: ${state.fileName} (${state.sizeLabel})"
                    ModelDownloadStateHolder.resetIfTerminal()
                    refreshStateFromStorage()
                } else if (state is ModelDownloadUiState.Failed) {
                    systemBannerMessageState = state.message
                    ModelDownloadStateHolder.resetIfTerminal()
                    refreshStateFromStorage()
                }
            }
        }
        handleVoiceLaunchIntent(intent)
    }

    @androidx.compose.runtime.Composable
    private fun navColors() = NavigationBarItemDefaults.colors(
        selectedIconColor = AtlasPrimary,
        selectedTextColor = AtlasTextPrimary,
        indicatorColor = AtlasSurfaceHigh,
        unselectedIconColor = AtlasTextSecondary,
        unselectedTextColor = AtlasTextSecondary
    )

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleVoiceLaunchIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshStateFromStorage()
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
                    completeServiceStart()
                } else {
                    systemBannerMessageState = "Conceda permissão de notificação para ativar lembretes."
                }
            }

            REQ_RECORD_AUDIO -> {
                if (granted) {
                    voiceController.startListening()
                } else {
                    systemBannerMessageState = "Permissão de microfone negada."
                }
            }
        }
    }

    override fun onDestroy() {
        voiceController.release()
        localModelRunner.close()
        uiScope.cancel()
        dbHelper.close()
        super.onDestroy()
    }

    private fun handleOrbTap(isSpeaking: Boolean) {
        when {
            isListeningState -> voiceController.stopListening()
            isSpeaking -> voiceController.stopSpeakingAndListening()
            else -> startVoiceCaptureWithPermission()
        }
    }

    private fun handleVoiceLaunchIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_START_VOICE_CAPTURE, false) == true) {
            intent.removeExtra(EXTRA_START_VOICE_CAPTURE)
            window.decorView.post {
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
                isListeningState = false
                partialTranscriptState = ""
            }

            VoiceCaptureState.Listening -> {
                isListeningState = true
                partialTranscriptState = ""
            }

            is VoiceCaptureState.Partial -> {
                isListeningState = true
                partialTranscriptState = state.text
            }

            is VoiceCaptureState.Result -> {
                isListeningState = false
                partialTranscriptState = ""
                processUserTurn(state.text, initiatedByVoice = true)
            }

            is VoiceCaptureState.Error -> {
                isListeningState = false
                partialTranscriptState = ""
                systemBannerMessageState = state.message
            }
        }
    }

    private fun processUserTurn(userInput: String, initiatedByVoice: Boolean) {
        if (userInput.isBlank() || isProcessingTurnState) return
        isProcessingTurnState = true

        uiScope.launch {
            try {
                val now = System.currentTimeMillis()
                val isHome = homeNetworkDetector.isOnHomeWifi()

                val turn = withContext(Dispatchers.IO) {
                    conversationEngine.handleTurn(
                        userInput = userInput,
                        nowMillis = now,
                        isHomeWifi = isHome
                    )
                }

                // Sincroniza todos os alarmes alterados pelo turno da conversa
                for (change in turn.alarmChanges) {
                    if (change.triggerAtMillis != null && change.triggerAtMillis > System.currentTimeMillis()) {
                        AtlasReminderScheduler.schedule(applicationContext, change.taskId, change.triggerAtMillis)
                    } else {
                        AtlasReminderScheduler.cancel(applicationContext, change.taskId)
                    }
                }

                quickRepliesState = turn.quickReplies
                activeBrainLabelState = turn.brainSource
                refreshStateFromStorage()

                if (initiatedByVoice) {
                    voiceController.speak(
                        text = turn.spokenReply,
                        respectSilentMode = true,
                        autoListenAfter = turn.expectFollowUp
                    )
                }
            } catch (e: Exception) {
                AtlasLogger.error(LogCategory.AI, "Erro ao processar turno conversacional", e)
            } finally {
                isProcessingTurnState = false
            }
        }
    }

    private fun clearChatHistory() {
        uiScope.launch {
            withContext(Dispatchers.IO) {
                chatRepository.clearAll()
            }
            refreshStateFromStorage()
        }
    }

    private fun updateTaskStatus(task: Task, status: TaskStatus, snoozedUntil: Long?) {
        uiScope.launch {
            withContext(Dispatchers.IO) {
                taskRepository.updateStatus(task.id, status, snoozedUntil)
                if (status == TaskStatus.SNOOZED && snoozedUntil != null) {
                    AtlasReminderScheduler.schedule(applicationContext, task.id, snoozedUntil)
                } else {
                    AtlasReminderScheduler.cancel(applicationContext, task.id)
                }
            }
            refreshStateFromStorage()
        }
    }

    private fun setExactTaskTime(task: Task, hour: Int, minute: Int) {
        uiScope.launch {
            withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                val zonedNow = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
                var target = zonedNow.with(LocalTime.of(hour, minute, 0, 0))
                if (target.toInstant().toEpochMilli() <= now) {
                    target = target.plusDays(1)
                }
                val epoch = target.toInstant().toEpochMilli()
                val hhmm = String.format(Locale.US, "%02d:%02d", hour, minute)
                val baseTitle = task.title.replace(Regex("\\s*\\(\\d{2}:\\d{2}\\)$"), "").trim()
                val updatedTitle = Task.sanitizeTitle("$baseTitle ($hhmm)")

                taskRepository.updateScheduleAndContext(
                    taskId = task.id,
                    title = updatedTitle,
                    status = TaskStatus.SNOOZED,
                    snoozedUntil = epoch
                )
                AtlasReminderScheduler.schedule(applicationContext, task.id, epoch)
            }
            refreshStateFromStorage()
        }
    }

    private fun clearTaskFixedTime(task: Task) {
        uiScope.launch {
            withContext(Dispatchers.IO) {
                val baseTitle = task.title.replace(Regex("\\s*\\(\\d{2}:\\d{2}\\)$"), "").trim()
                taskRepository.updateScheduleAndContext(
                    taskId = task.id,
                    title = baseTitle,
                    status = TaskStatus.OPEN,
                    snoozedUntil = null
                )
                AtlasReminderScheduler.cancel(applicationContext, task.id)
            }
            refreshStateFromStorage()
        }
    }

    private fun cycleTaskContext(task: Task) {
        val order = listOf(ContextTag.HOME, ContextTag.PC, ContextTag.OUTSIDE, ContextTag.QUICK, ContextTag.ANY)
        val next = order[(order.indexOf(task.contextTag) + 1) % order.size]
        uiScope.launch {
            withContext(Dispatchers.IO) {
                taskRepository.updateScheduleAndContext(
                    taskId = task.id,
                    contextTag = next,
                    status = task.status,
                    snoozedUntil = task.snoozedUntil
                )
            }
            refreshStateFromStorage()
        }
    }

    private fun deleteTask(task: Task) {
        uiScope.launch {
            withContext(Dispatchers.IO) {
                AtlasReminderScheduler.cancel(applicationContext, task.id)
                taskRepository.delete(task.id)
            }
            refreshStateFromStorage()
        }
    }

    private fun activateServiceInOneTap() {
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
        completeServiceStart()
    }

    private fun completeServiceStart() {
        if (!homeNetworkDetector.hasSavedHomeSignature()) {
            homeNetworkDetector.saveCurrentWifiAsHome()
        }
        AtlasForegroundService.start(this)
        window.decorView.postDelayed({ refreshStateFromStorage() }, 300L)
    }

    private fun togglePassiveService() {
        if (AtlasServiceState.isRunning) {
            AtlasForegroundService.stop(this)
            window.decorView.postDelayed({ refreshStateFromStorage() }, 300L)
        } else {
            activateServiceInOneTap()
        }
    }

    private fun saveCurrentWifiAsHome() {
        val fp = homeNetworkDetector.saveCurrentWifiAsHome()
        systemBannerMessageState = if (fp != null) {
            AtlasLogger.info(LogCategory.WIFI, "Assinatura doméstica salva: ${fp.summary()}")
            "Wi-Fi de casa salvo: ${fp.summary()}"
        } else {
            "Conecte-se ao Wi-Fi de casa antes de salvar."
        }
        refreshStateFromStorage()
    }

    private fun triggerNudgeNow() {
        AtlasForegroundService.triggerEvaluation(this, bypassGlobalCooldown = true)
        systemBannerMessageState = "Avaliação manual enviada ao serviço."
    }

    private fun runDeviceSelfTests() {
        if (isRunningSelfTestState) return
        isRunningSelfTestState = true
        uiScope.launch {
            try {
                selfTestResultsState = AtlasSelfTester.runAll(applicationContext, voiceController)
            } finally {
                isRunningSelfTestState = false
            }
        }
    }

    private fun showVoicePickerDialog() {
        val voices = voiceController.listPtBrVoices()
        if (voices.isEmpty()) {
            systemBannerMessageState = "Nenhuma voz pt-BR encontrada ainda. Baixe vozes no Android."
            return
        }
        val labels = voices.map { it.displayLabel }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Escolher Voz do Atlas (pt-BR)")
            .setItems(labels) { _, which ->
                val chosen = voices[which]
                if (voiceController.selectVoiceByName(chosen.name, speakSample = true)) {
                    activeVoiceNameState = voiceController.activeVoiceName
                    systemBannerMessageState = "Voz selecionada: ${chosen.name}"
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun openAndroidTtsSettings() {
        runCatching { startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }
            .onFailure {
                runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
            }
    }

    private fun showManageLocalAiDialog() {
        val activeModel = modelStorageManager.getActiveModelFile()
        val options = mutableListOf(
            QwenModelPreset.QWEN3_4B.displayName,
            QwenModelPreset.QWEN_3B.displayName,
            QwenModelPreset.QWEN_1_5B.displayName,
            "Importar arquivo .gguf já salvo no celular"
        )
        if (activeModel != null) {
            options.add("Remover modelo instalado (${activeModel.name})")
        }

        AlertDialog.Builder(this)
            .setTitle("Cérebro Offline (Qwen GGUF)")
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> AtlasForegroundService.startModelDownload(this, QwenModelPreset.QWEN3_4B)
                    1 -> AtlasForegroundService.startModelDownload(this, QwenModelPreset.QWEN_3B)
                    2 -> AtlasForegroundService.startModelDownload(this, QwenModelPreset.QWEN_1_5B)
                    3 -> modelPickerLauncher.launch(arrayOf("*/*"))
                    4 -> activeModel?.let { file ->
                        uiScope.launch {
                            withContext(Dispatchers.IO) {
                                localModelRunner.unloadNow()
                                modelStorageManager.deleteModel(file.name)
                            }
                            systemBannerMessageState = "Modelo removido."
                            refreshStateFromStorage()
                        }
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun importModelFromUri(uri: Uri) {
        systemBannerMessageState = "Importando modelo .gguf…"
        uiScope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    localModelRunner.unloadNow()
                    modelStorageManager.importModelFromUri(uri)
                }
                systemBannerMessageState = "Modelo importado: ${imported.name} (${modelStorageManager.formatSize(imported)})"
                refreshStateFromStorage()
            } catch (e: Exception) {
                systemBannerMessageState = "Falha ao importar: ${e.message}"
            }
        }
    }

    private fun checkForGitHubUpdate() {
        systemBannerMessageState = "Consultando releases em ${appUpdater.getRepository()}…"
        uiScope.launch {
            val result = withContext(Dispatchers.IO) { appUpdater.checkForUpdate() }
            when (result) {
                is UpdateCheckResult.UpToDate -> {
                    AtlasLogger.info(LogCategory.UPDATER, "App atualizado (v${result.currentVersion}).")
                    systemBannerMessageState = "Atlas já está na versão mais recente (v${result.currentVersion})."
                }

                is UpdateCheckResult.Error -> {
                    AtlasLogger.warn(LogCategory.UPDATER, result.message)
                    systemBannerMessageState = result.message
                }

                is UpdateCheckResult.UpdateAvailable -> {
                    AtlasLogger.info(LogCategory.UPDATER, "Nova versão encontrada: ${result.release.tagName}")
                    showUpdateDialog(result.release)
                }
            }
        }
    }

    private fun showUpdateDialog(release: GitHubReleaseInfo) {
        AlertDialog.Builder(this)
            .setTitle("Atualização disponível (${release.tagName})")
            .setMessage("Deseja baixar e instalar ${release.apkAssetName}?")
            .setPositiveButton("Baixar e instalar") { _, _ ->
                downloadAndInstallApk(release)
            }
            .setNegativeButton("Agora não", null)
            .show()
    }

    private fun downloadAndInstallApk(release: GitHubReleaseInfo) {
        if (!appUpdater.canRequestPackageInstalls()) {
            systemBannerMessageState = "Autorize instalar atualizações desta fonte e tente novamente."
            runCatching { startActivity(appUpdater.createUnknownSourcesSettingsIntent()) }
            return
        }
        uiScope.launch {
            try {
                val apkFile = withContext(Dispatchers.IO) {
                    appUpdater.downloadApk(release) { pct ->
                        runOnUiThread { systemBannerMessageState = "Baixando atualização: $pct%…" }
                    }
                }
                startActivity(appUpdater.createInstallIntent(apkFile))
            } catch (e: Exception) {
                AtlasLogger.error(LogCategory.UPDATER, "Falha ao baixar APK", e)
                systemBannerMessageState = "Erro no download: ${e.message}"
            }
        }
    }

    private fun refreshStateFromStorage() {
        isServiceRunningState = AtlasServiceState.isRunning
        isHomeWifiState = homeNetworkDetector.isOnHomeWifi()

        val savedWifi = homeNetworkDetector.getSavedHomeFingerprint()
        wifiStatusTextState = when {
            savedWifi == null -> "Wi-Fi de casa: Não configurado"
            isHomeWifiState -> "Wi-Fi de casa: Conectado (${savedWifi.summary()})"
            else -> "Wi-Fi de casa: Fora (${savedWifi.summary()})"
        }

        val activeModel = modelStorageManager.getActiveModelFile()
        hasInstalledModelState = activeModel != null
        modelStatusTextState = when {
            !LlamaNativeBridge.isAvailable -> "Engine nativa indisponível"
            activeModel != null -> "Instalado: ${activeModel.name} (${modelStorageManager.formatSize(activeModel)})"
            else -> "Nenhum .gguf instalado (usando Diálogo Contextual)"
        }

        activeBrainLabelState = when {
            remoteAiClient.mode == AiBackendMode.GEMINI_CLOUD && remoteAiClient.geminiApiKey.isNotBlank() -> "Gemini"
            remoteAiClient.mode == AiBackendMode.OLLAMA_LAN -> "Ollama LAN"
            activeModel != null -> activeModel.name.substringBefore(".gguf")
            else -> "Contextual"
        }

        activeVoiceNameState = voiceController.activeVoiceName
        autoFollowUpState = voiceController.autoFollowUpEnabled
        aiModeState = remoteAiClient.mode
        ollamaUrlState = remoteAiClient.ollamaBaseUrl
        ollamaModelState = remoteAiClient.ollamaModel
        geminiKeyState = remoteAiClient.geminiApiKey
        updaterRepoState = appUpdater.getRepository()

        uiScope.launch {
            val (messages, tasks) = withContext(Dispatchers.IO) {
                chatRepository.getRecentChronological(limit = 60) to taskRepository.getActiveTasks()
            }
            chatMessagesState = messages
            activeTasksState = tasks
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
