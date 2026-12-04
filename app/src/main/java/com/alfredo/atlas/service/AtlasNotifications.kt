package com.alfredo.atlas.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.alfredo.atlas.R
import com.alfredo.atlas.ui.MainActivity

object AtlasNotifications {
    const val CHANNEL_PASSIVE_SERVICE = "atlas_passive_service"
    const val CHANNEL_NUDGES = "atlas_nudges"

    const val NOTIFICATION_ID_FOREGROUND = 1001
    const val NOTIFICATION_ID_MODEL_DOWNLOAD = 1002
    const val NOTIFICATION_ID_NUDGE = 2001

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val serviceChannel = NotificationChannel(
            CHANNEL_PASSIVE_SERVICE,
            context.getString(R.string.channel_service_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.channel_service_desc)
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }

        val nudgeChannel = NotificationChannel(
            CHANNEL_NUDGES,
            context.getString(R.string.channel_nudge_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.channel_nudge_desc)
        }

        manager.createNotificationChannel(serviceChannel)
        manager.createNotificationChannel(nudgeChannel)
    }

    fun buildForegroundNotification(context: Context, isHomeWifi: Boolean): Notification {
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            100,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val voiceCaptureIntent = MainActivity.createVoiceCaptureIntent(context)
        val voicePendingIntent = PendingIntent.getActivity(
            context,
            101,
            voiceCaptureIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusText = if (isHomeWifi) {
            context.getString(R.string.service_notification_home)
        } else {
            context.getString(R.string.service_notification_away)
        }

        return NotificationCompat.Builder(context, CHANNEL_PASSIVE_SERVICE)
            .setSmallIcon(R.drawable.ic_atlas_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(statusText)
            .setContentIntent(contentPendingIntent)
            .addAction(
                R.drawable.ic_atlas_mic,
                context.getString(R.string.notification_action_speak),
                voicePendingIntent
            )
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    fun postNudgeNotification(
        context: Context,
        taskId: Long,
        message: String
    ): Boolean {
        if (!canPostNotifications(context)) return false

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            200,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val baseCode = ((taskId % 100_000L).toInt() * 10) + 1000

        val doneIntent = buildActionPendingIntent(
            context,
            NudgeActionReceiver.ACTION_TASK_DONE,
            taskId,
            baseCode + 1
        )
        val snoozeIntent = buildActionPendingIntent(
            context,
            NudgeActionReceiver.ACTION_TASK_SNOOZE_30M,
            taskId,
            baseCode + 2
        )
        val interruptedIntent = buildActionPendingIntent(
            context,
            NudgeActionReceiver.ACTION_TASK_INTERRUPTED,
            taskId,
            baseCode + 3
        )
        val dismissIntent = buildActionPendingIntent(
            context,
            NudgeActionReceiver.ACTION_NUDGE_DISMISSED,
            taskId,
            baseCode + 4
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_NUDGES)
            .setSmallIcon(R.drawable.ic_atlas_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(contentIntent)
            .setDeleteIntent(dismissIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .addAction(0, context.getString(R.string.nudge_action_done), doneIntent)
            .addAction(0, context.getString(R.string.nudge_action_snooze_30m), snoozeIntent)
            .addAction(0, context.getString(R.string.nudge_action_interrupted), interruptedIntent)
            .build()

        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_NUDGE, notification)
        return true
    }

    fun cancelNudgeNotification(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_NUDGE)
    }

    fun postDownloadProgressNotification(
        context: Context,
        title: String,
        detail: String,
        percent: Int
    ) {
        if (!canPostNotifications(context)) return

        val cancelIntent = Intent(context, AtlasForegroundService::class.java).apply {
            action = AtlasForegroundService.ACTION_CANCEL_MODEL_DOWNLOAD
        }
        val cancelPendingIntent = PendingIntent.getService(
            context,
            105,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_PASSIVE_SERVICE)
            .setSmallIcon(R.drawable.ic_atlas_notification)
            .setContentTitle(title)
            .setContentText(detail)
            .setProgress(100, percent.coerceIn(0, 100), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(0, context.getString(R.string.updater_dialog_cancel), cancelPendingIntent)
            .build()

        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_MODEL_DOWNLOAD, notification)
    }

    fun cancelDownloadProgressNotification(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_MODEL_DOWNLOAD)
    }

    fun canPostNotifications(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun buildActionPendingIntent(
        context: Context,
        action: String,
        taskId: Long,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, NudgeActionReceiver::class.java).apply {
            this.action = action
            putExtra(NudgeActionReceiver.EXTRA_TASK_ID, taskId)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
