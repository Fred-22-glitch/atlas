package com.alfredo.atlas.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.alfredo.atlas.context.HomeNetworkDetector
import com.alfredo.atlas.core.TimeSlotHelper
import com.alfredo.atlas.data.AtlasDbHelper
import com.alfredo.atlas.data.RoutineEventType
import com.alfredo.atlas.data.RoutineSignal
import com.alfredo.atlas.data.RoutineSignalRepository
import com.alfredo.atlas.data.TaskRepository
import com.alfredo.atlas.data.TaskStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class NudgeActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val taskId = intent.getLongExtra(EXTRA_TASK_ID, -1L)
        if (taskId <= 0L) return

        val pendingResult = goAsync()
        val appContext = context.applicationContext

        CoroutineScope(Dispatchers.IO).launch {
            val dbHelper = AtlasDbHelper(appContext)
            try {
                val taskRepo = TaskRepository(dbHelper)
                val signalRepo = RoutineSignalRepository(dbHelper)
                val isHomeWifi = HomeNetworkDetector(appContext).isOnHomeWifi()
                val now = System.currentTimeMillis()
                val slot = TimeSlotHelper.fromEpochMillis(now)

                when (action) {
                    ACTION_TASK_DONE -> {
                        AtlasServiceState.consumePendingNudge(appContext, taskId)
                        AtlasReminderScheduler.cancel(appContext, taskId)
                        taskRepo.updateStatus(taskId, TaskStatus.DONE, null)
                        signalRepo.record(
                            RoutineSignal(
                                timestamp = now,
                                hourOfDay = slot.hourOfDay,
                                dayOfWeek = slot.dayOfWeek,
                                isHomeWifi = isHomeWifi,
                                eventType = RoutineEventType.NUDGE_ACCEPTED,
                                taskId = taskId
                            )
                        )
                        AtlasNotifications.cancelNudgeNotification(appContext)
                    }

                    ACTION_TASK_SNOOZE_30M -> {
                        AtlasServiceState.consumePendingNudge(appContext, taskId)
                        val snoozeTarget = now + SNOOZE_30M_MS
                        taskRepo.updateStatus(taskId, TaskStatus.SNOOZED, snoozeTarget)
                        AtlasReminderScheduler.schedule(appContext, taskId, snoozeTarget)
                        signalRepo.record(
                            RoutineSignal(
                                timestamp = now,
                                hourOfDay = slot.hourOfDay,
                                dayOfWeek = slot.dayOfWeek,
                                isHomeWifi = isHomeWifi,
                                eventType = RoutineEventType.NUDGE_ACCEPTED,
                                taskId = taskId
                            )
                        )
                        AtlasNotifications.cancelNudgeNotification(appContext)
                    }

                    ACTION_TASK_INTERRUPTED -> {
                        AtlasServiceState.consumePendingNudge(appContext, taskId)
                        taskRepo.updateStatus(taskId, TaskStatus.INTERRUPTED, null)
                        signalRepo.record(
                            RoutineSignal(
                                timestamp = now,
                                hourOfDay = slot.hourOfDay,
                                dayOfWeek = slot.dayOfWeek,
                                isHomeWifi = isHomeWifi,
                                eventType = RoutineEventType.NUDGE_ACCEPTED,
                                taskId = taskId
                            )
                        )
                        AtlasNotifications.cancelNudgeNotification(appContext)
                    }

                    ACTION_NUDGE_DISMISSED -> {
                        // Só registra nudge_ignored se o usuário descartou sem clicar em nenhuma ação.
                        val consumed = AtlasServiceState.consumePendingNudge(appContext, taskId)
                        if (consumed != null) {
                            signalRepo.record(
                                RoutineSignal(
                                    timestamp = now,
                                    hourOfDay = slot.hourOfDay,
                                    dayOfWeek = slot.dayOfWeek,
                                    isHomeWifi = isHomeWifi,
                                    eventType = RoutineEventType.NUDGE_IGNORED,
                                    taskId = taskId
                                )
                            )
                        }
                    }
                }
            } finally {
                dbHelper.close()
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_TASK_DONE = "com.alfredo.atlas.action.TASK_DONE"
        const val ACTION_TASK_SNOOZE_30M = "com.alfredo.atlas.action.TASK_SNOOZE_30M"
        const val ACTION_TASK_INTERRUPTED = "com.alfredo.atlas.action.TASK_INTERRUPTED"
        const val ACTION_NUDGE_DISMISSED = "com.alfredo.atlas.action.NUDGE_DISMISSED"
        const val EXTRA_TASK_ID = "extra_task_id"
        private const val SNOOZE_30M_MS = 30L * 60_000L
    }
}
