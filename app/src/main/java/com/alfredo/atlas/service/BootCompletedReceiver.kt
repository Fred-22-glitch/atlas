package com.alfredo.atlas.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val appContext = context.applicationContext
        runCatching {
            AtlasReminderScheduler.rescheduleAllFutureTasks(appContext)
        }
        if (!AtlasServiceState.isAutoStartEnabled(appContext)) return
        runCatching {
            AtlasForegroundService.start(appContext)
        }
    }
}
