package com.alfredo.atlas.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.alfredo.atlas.data.AtlasDbHelper
import com.alfredo.atlas.data.TaskRepository
import com.alfredo.atlas.llm.DeterministicNudgeGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class ScheduledReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_FIRE_REMINDER) return
        val taskId = intent.getLongExtra(EXTRA_TASK_ID, -1L)
        if (taskId <= 0L) return

        val pendingResult = goAsync()
        val appContext = context.applicationContext

        CoroutineScope(Dispatchers.IO).launch {
            val dbHelper = AtlasDbHelper(appContext)
            try {
                val repo = TaskRepository(dbHelper)
                val task = repo.getById(taskId) ?: return@launch
                if (!task.isActive) return@launch

                val now = System.currentTimeMillis()
                val snoozedUntil = task.snoozedUntil
                if (snoozedUntil != null && snoozedUntil > now + 60_000L) {
                    // Tarefa foi reagendada para mais tarde; reprograma o alarme.
                    AtlasReminderScheduler.schedule(appContext, task.id, snoozedUntil)
                    return@launch
                }

                AtlasNotifications.ensureChannels(appContext)
                val message = task.nudgeText?.takeIf { it.isNotBlank() }
                    ?: DeterministicNudgeGenerator.generate(task.title, task.contextTag, task.status)

                val posted = AtlasNotifications.postNudgeNotification(
                    context = appContext,
                    taskId = task.id,
                    message = message
                )
                if (posted) {
                    AtlasServiceState.setPendingNudge(appContext, task.id, now)
                    repo.markNudged(task.id, now)
                }
            } finally {
                dbHelper.close()
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_FIRE_REMINDER = "com.alfredo.atlas.action.FIRE_SCHEDULED_REMINDER"
        const val EXTRA_TASK_ID = "extra_task_id"
    }
}
