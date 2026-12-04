package com.alfredo.atlas.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AtlasForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var dbHelper: AtlasDbHelper
    private lateinit var taskRepository: TaskRepository
    private lateinit var signalRepository: RoutineSignalRepository
    private lateinit var homeNetworkDetector: HomeNetworkDetector
    private lateinit var userPresenceReceiver: UserPresenceReceiver
    private val decisionEngine = NudgeDecisionEngine()

    private var receiverRegistered = false

    override fun onCreate() {
        super.onCreate()
        dbHelper = AtlasDbHelper(applicationContext)
        taskRepository = TaskRepository(dbHelper)
        signalRepository = RoutineSignalRepository(dbHelper)
        homeNetworkDetector = HomeNetworkDetector(applicationContext)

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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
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

            else -> {
                promoteToForeground(homeNetworkDetector.isOnHomeWifi())
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        AtlasServiceState.isRunning = false
        if (receiverRegistered) {
            runCatching { unregisterReceiver(userPresenceReceiver) }
            receiverRegistered = false
        }
        homeNetworkDetector.stopMonitoring()
        serviceScope.cancel()
        dbHelper.close()
        super.onDestroy()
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
        const val EXTRA_BYPASS_GLOBAL_COOLDOWN = "extra_bypass_global_cooldown"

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
    }
}
