package com.alfredo.atlas.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.alfredo.atlas.data.AtlasDbHelper
import com.alfredo.atlas.data.TaskRepository

object AtlasReminderScheduler {

    fun schedule(context: Context, taskId: Long, triggerAtMillis: Long) {
        if (taskId <= 0L || triggerAtMillis <= System.currentTimeMillis()) return
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pendingIntent = buildPendingIntent(appContext, taskId)

        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            triggerAtMillis,
            pendingIntent
        )
    }

    fun cancel(context: Context, taskId: Long) {
        if (taskId <= 0L) return
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(buildPendingIntent(appContext, taskId))
    }

    fun rescheduleAllFutureTasks(context: Context) {
        val appContext = context.applicationContext
        val dbHelper = AtlasDbHelper(appContext)
        try {
            val now = System.currentTimeMillis()
            val repo = TaskRepository(dbHelper)
            val scheduledTasks = repo.getFutureScheduledTasks(now)
            for (task in scheduledTasks) {
                val target = task.snoozedUntil ?: continue
                if (target > now) {
                    schedule(appContext, task.id, target)
                }
            }
        } finally {
            dbHelper.close()
        }
    }

    private fun buildPendingIntent(context: Context, taskId: Long): PendingIntent {
        val intent = Intent(context, ScheduledReminderReceiver::class.java).apply {
            action = ScheduledReminderReceiver.ACTION_FIRE_REMINDER
            putExtra(ScheduledReminderReceiver.EXTRA_TASK_ID, taskId)
        }
        val requestCode = ((taskId % 100_000L).toInt()) + 50_000
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
