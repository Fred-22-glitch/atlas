package com.alfredo.atlas.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.alfredo.atlas.context.HomeNetworkDetector
import com.alfredo.atlas.context.UserPresenceReceiver
import com.alfredo.atlas.core.NudgeDecisionEngine
import com.alfredo.atlas.core.TimeSlotHelper
import com.alfredo.atlas.data.AtlasDbHelper
import com.alfredo.atlas.data.RoutineEventType
import com.alfredo.atlas.data.RoutineSignal
import com.alfredo.atlas.data.RoutineSignalRepository
import com.alfredo.atlas.data.TaskRepository
import com.alfredo.atlas.llm.HybridTaskInputParser
import com.alfredo.atlas.llm.LocalPhoneModelRunner
import com.alfredo.atlas.llm.ModelStorageManager
import com.alfredo.atlas.llm.ParseOrigin
import com.alfredo.atlas.llm.QwenModelPreset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AtlasForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var dbHelper: AtlasDbHelper
    private lateinit var taskRepository: TaskRepository
    private lateinit var signalRepository: RoutineSignalRepository
    private lateinit var homeNetworkDetector: HomeNetworkDetector
    private lateinit var modelStorageManager: ModelStorageManager
    private lateinit var localModelRunner: LocalPhoneModelRunner
    private lateinit var hybridParser: HybridTaskInputParser
    private lateinit var userPresenceReceiver: UserPresenceReceiver
    private lateinit var powerManager: PowerManager
    private val decisionEngine = NudgeDecisionEngine()

    private var receiverRegistered = false
    private var periodicEvalJob: Job? = null
    private var modelDownloadJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        dbHelper = AtlasDbHelper(applicationContext)
        taskRepository = TaskRepository(dbHelper)
        signalRepository = RoutineSignalRepository(dbHelper)
        homeNetworkDetector = HomeNetworkDetector(applicationContext)
        modelStorageManager = ModelStorageManager(applicationContext)
        localModelRunner = LocalPhoneModelRunner(
            modelFileProvider = { modelStorageManager.getActiveModelFile() }
        )
        hybridParser = HybridTaskInputParser(localRunner = localModelRunner)
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager

        AtlasNotifications.ensureChannels(applicationContext)
        promoteToForeground(homeNetworkDetector.isOnHomeWifi())
        AtlasServiceState.isRunning = true
        AtlasServiceState.setAutoStartEnabled(applicationContext, true)

        userPresenceReceiver = UserPresenceReceiver {
            serviceScope.launch {
                handleUserUnlock()
            }
        }
        ContextCompat.registerReceiver(
            this,
            userPresenceReceiver,
            UserPresenceReceiver.createIntentFilter(),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiverRegistered = true

        homeNetworkDetector.startMonitoring { isHomeWifi ->
            serviceScope.launch {
                handleHomeWifiTransition(isHomeWifi)
            }
        }

        // Reprograma alarmes futuros e inicia checagem oportunista periódica leve.
        serviceScope.launch {
            AtlasReminderScheduler.rescheduleAllFutureTasks(applicationContext)
        }
        startPeriodicOpportunisticEvaluator()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                modelDownloadJob?.cancel()
                AtlasServiceState.setAutoStartEnabled(applicationContext, false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_EVALUATE_NOW -> {
                val bypassGlobalCooldown =
                    intent.getBooleanExtra(EXTRA_BYPASS_GLOBAL_COOLDOWN, false)
                serviceScope.launch {
                    evaluateAndMaybeNudge(bypassGlobalCooldown = bypassGlobalCooldown)
                }
            }

            ACTION_ENRICH_TASK -> {
                val taskId = intent.getLongExtra(EXTRA_TASK_ID, -1L)
                if (taskId > 0L) {
                    serviceScope.launch {
                        enrichTaskWithLocalAi(taskId)
                    }
                }
            }

            ACTION_DOWNLOAD_MODEL -> {
                val preset = QwenModelPreset.fromId(intent.getStringExtra(EXTRA_PRESET_ID))
                startBackgroundModelDownload(preset)
            }

            ACTION_CANCEL_MODEL_DOWNLOAD -> {
                modelDownloadJob?.cancel()
            }

            else -> {
                promoteToForeground(homeNetworkDetector.isOnHomeWifi())
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        AtlasServiceState.isRunning = false
        periodicEvalJob?.cancel()
        modelDownloadJob?.cancel()
        AtlasNotifications.cancelDownloadProgressNotification(applicationContext)
        if (receiverRegistered) {
            runCatching { unregisterReceiver(userPresenceReceiver) }
            receiverRegistered = false
        }
        homeNetworkDetector.stopMonitoring()
        localModelRunner.close()
        serviceScope.cancel()
        dbHelper.close()
        super.onDestroy()
    }

    private fun startPeriodicOpportunisticEvaluator() {
        periodicEvalJob?.cancel()
        periodicEvalJob = serviceScope.launch {
            while (isActive) {
                delay(PERIODIC_EVAL_INTERVAL_MS)
                // Só avalia se o usuário estiver com a tela ativa (não acorda o telefone à toa).
                if (powerManager.isInteractive) {
                    evaluateAndMaybeNudge(bypassGlobalCooldown = false)
                }
            }
        }
    }

    private suspend fun enrichTaskWithLocalAi(taskId: Long) {
        if (!localModelRunner.isNativeAvailable || !localModelRunner.hasInstalledModel()) return
        val existing = taskRepository.getById(taskId) ?: return
        if (!existing.isActive) return

        val result = runCatching {
            hybridParser.parseDetailed(existing.rawInput)
        }.getOrNull() ?: return

        if (result.origin != ParseOrigin.LOCAL_QWEN) return

        val refined = result.draft
        taskRepository.updateEnrichedFields(
            taskId = taskId,
            title = refined.title,
            contextTag = refined.contextTag,
            urgency = refined.urgency,
            nudgeText = refined.nudgeText
        )
    }

    private fun startBackgroundModelDownload(preset: QwenModelPreset) {
        if (modelDownloadJob?.isActive == true) return
        modelDownloadJob = serviceScope.launch {
            try {
                localModelRunner.unloadNow()
                ModelDownloadStateHolder.update(
                    ModelDownloadUiState.Downloading(preset, 0, 0L, preset.expectedBytes)
                )
                AtlasNotifications.postDownloadProgressNotification(
                    context = applicationContext,
                    title = "Baixando IA do Atlas",
                    detail = "${preset.displayName} • 0%",
                    percent = 0
                )

                val file = modelStorageManager.downloadPreset(preset) { downloaded, total, percent ->
                    ModelDownloadStateHolder.update(
                        ModelDownloadUiState.Downloading(preset, percent, downloaded, total)
                    )
                    AtlasNotifications.postDownloadProgressNotification(
                        context = applicationContext,
                        title = "Baixando IA do Atlas ($percent%)",
                        detail = "${modelStorageManager.formatBytes(downloaded)} / ${modelStorageManager.formatBytes(total)}",
                        percent = percent
                    )
                }

                val sizeLabel = modelStorageManager.formatSize(file)
                ModelDownloadStateHolder.update(
                    ModelDownloadUiState.Completed(file.name, sizeLabel)
                )
            } catch (_: CancellationException) {
                ModelDownloadStateHolder.update(ModelDownloadUiState.Failed("Download da IA cancelado."))
            } catch (e: Exception) {
                ModelDownloadStateHolder.update(
                    ModelDownloadUiState.Failed(e.message ?: "Erro ao baixar modelo Qwen.")
                )
            } finally {
                AtlasNotifications.cancelDownloadProgressNotification(applicationContext)
                modelDownloadJob = null
            }
        }
    }

    private fun promoteToForeground(isHomeWifi: Boolean) {
        val notification = AtlasNotifications.buildForegroundNotification(
            applicationContext,
            isHomeWifi
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                AtlasNotifications.NOTIFICATION_ID_FOREGROUND,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(AtlasNotifications.NOTIFICATION_ID_FOREGROUND, notification)
        }
    }

    private fun updateForegroundNotification(isHomeWifi: Boolean) {
        val notification = AtlasNotifications.buildForegroundNotification(
            applicationContext,
            isHomeWifi
        )
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(AtlasNotifications.NOTIFICATION_ID_FOREGROUND, notification)
    }

    private fun handleUserUnlock() {
        val now = System.currentTimeMillis()
        val isHomeWifi = homeNetworkDetector.isOnHomeWifi()
        val slot = TimeSlotHelper.fromEpochMillis(now)

        signalRepository.record(
            RoutineSignal(
                timestamp = now,
                hourOfDay = slot.hourOfDay,
                dayOfWeek = slot.dayOfWeek,
                isHomeWifi = isHomeWifi,
                eventType = RoutineEventType.UNLOCK
            )
        )

        evaluateAndMaybeNudge(now = now, isHomeWifi = isHomeWifi, bypassGlobalCooldown = false)
    }

    private fun handleHomeWifiTransition(isHomeWifi: Boolean) {
        val now = System.currentTimeMillis()
        val slot = TimeSlotHelper.fromEpochMillis(now)

        updateForegroundNotification(isHomeWifi)

        signalRepository.record(
            RoutineSignal(
                timestamp = now,
                hourOfDay = slot.hourOfDay,
                dayOfWeek = slot.dayOfWeek,
                isHomeWifi = isHomeWifi,
                eventType = if (isHomeWifi) {
                    RoutineEventType.WIFI_HOME_ON
                } else {
                    RoutineEventType.WIFI_HOME_OFF
                }
            )
        )

        evaluateAndMaybeNudge(now = now, isHomeWifi = isHomeWifi, bypassGlobalCooldown = false)
    }

    private fun evaluateAndMaybeNudge(
        now: Long = System.currentTimeMillis(),
        isHomeWifi: Boolean = homeNetworkDetector.isOnHomeWifi(),
        bypassGlobalCooldown: Boolean = false
    ) {
        expireStalePendingNudgeIfNeeded(now, isHomeWifi)

        val slot = TimeSlotHelper.fromEpochMillis(now)
        val tasks = taskRepository.getActiveTasks()
        val routineStats = signalRepository.getSlotStats(slot.hourOfDay, slot.dayOfWeek)
        val lastGlobalNudgeAt = if (bypassGlobalCooldown) {
            null
        } else {
            taskRepository.getLastGlobalNudgeTimestamp()
        }

        val decision = decisionEngine.decide(
            tasks = tasks,
            nowMillis = now,
            isHomeWifi = isHomeWifi,
            routineStats = routineStats,
            lastGlobalNudgeAtMillis = lastGlobalNudgeAt
        ) ?: return

        val posted = AtlasNotifications.postNudgeNotification(
            context = applicationContext,
            taskId = decision.task.id,
            message = decision.message
        )
        if (posted) {
            AtlasServiceState.setPendingNudge(applicationContext, decision.task.id, now)
            taskRepository.markNudged(decision.task.id, now)
        }
    }

    private fun expireStalePendingNudgeIfNeeded(now: Long, isHomeWifi: Boolean) {
        val pending = AtlasServiceState.getPendingNudge(applicationContext) ?: return
        if (now - pending.sentAtMillis < AtlasServiceState.NUDGE_EXPIRATION_MS) return

        val consumed = AtlasServiceState.consumePendingNudge(applicationContext, pending.taskId)
        if (consumed != null) {
            AtlasNotifications.cancelNudgeNotification(applicationContext)
            val slot = TimeSlotHelper.fromEpochMillis(consumed.sentAtMillis)
            signalRepository.record(
                RoutineSignal(
                    timestamp = now,
                    hourOfDay = slot.hourOfDay,
                    dayOfWeek = slot.dayOfWeek,
                    isHomeWifi = isHomeWifi,
                    eventType = RoutineEventType.NUDGE_IGNORED,
                    taskId = consumed.taskId
                )
            )
        }
    }

    companion object {
        const val ACTION_START = "com.alfredo.atlas.service.START"
        const val ACTION_STOP = "com.alfredo.atlas.service.STOP"
        const val ACTION_EVALUATE_NOW = "com.alfredo.atlas.service.EVALUATE_NOW"
        const val ACTION_ENRICH_TASK = "com.alfredo.atlas.service.ENRICH_TASK"
        const val ACTION_DOWNLOAD_MODEL = "com.alfredo.atlas.service.DOWNLOAD_MODEL"
        const val ACTION_CANCEL_MODEL_DOWNLOAD = "com.alfredo.atlas.service.CANCEL_MODEL_DOWNLOAD"

        const val EXTRA_BYPASS_GLOBAL_COOLDOWN = "extra_bypass_global_cooldown"
        const val EXTRA_TASK_ID = "extra_task_id"
        const val EXTRA_PRESET_ID = "extra_preset_id"

        private const val PERIODIC_EVAL_INTERVAL_MS = 20L * 60_000L

        fun start(context: Context) {
            val intent = Intent(context, AtlasForegroundService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, AtlasForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun triggerEvaluation(context: Context, bypassGlobalCooldown: Boolean = false) {
            val intent = Intent(context, AtlasForegroundService::class.java).apply {
                action = ACTION_EVALUATE_NOW
                putExtra(EXTRA_BYPASS_GLOBAL_COOLDOWN, bypassGlobalCooldown)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun enqueueAiEnrichment(context: Context, taskId: Long) {
            if (taskId <= 0L) return
            val intent = Intent(context, AtlasForegroundService::class.java).apply {
                action = ACTION_ENRICH_TASK
                putExtra(EXTRA_TASK_ID, taskId)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startModelDownload(context: Context, preset: QwenModelPreset) {
            val intent = Intent(context, AtlasForegroundService::class.java).apply {
                action = ACTION_DOWNLOAD_MODEL
                putExtra(EXTRA_PRESET_ID, preset.id)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancelModelDownload(context: Context) {
            val intent = Intent(context, AtlasForegroundService::class.java).apply {
                action = ACTION_CANCEL_MODEL_DOWNLOAD
            }
            context.startService(intent)
        }
    }
}
