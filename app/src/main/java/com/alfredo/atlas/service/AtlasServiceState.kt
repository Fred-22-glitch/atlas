package com.alfredo.atlas.service

import android.content.Context

data class PendingNudge(
    val taskId: Long,
    val sentAtMillis: Long
)

object AtlasServiceState {
    private const val PREFS_NAME = "atlas_service_state"
    private const val KEY_AUTO_START = "auto_start_enabled"
    private const val KEY_PENDING_TASK_ID = "pending_nudge_task_id"
    private const val KEY_PENDING_SENT_AT = "pending_nudge_sent_at"

    const val NUDGE_EXPIRATION_MS = 30L * 60_000L

    @Volatile
    var isRunning: Boolean = false

    fun isAutoStartEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_AUTO_START, true)
    }

    fun setAutoStartEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_AUTO_START, enabled).apply()
    }

    @Synchronized
    fun setPendingNudge(context: Context, taskId: Long, sentAtMillis: Long) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putLong(KEY_PENDING_TASK_ID, taskId)
            .putLong(KEY_PENDING_SENT_AT, sentAtMillis)
            .apply()
    }

    @Synchronized
    fun getPendingNudge(context: Context): PendingNudge? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val taskId = prefs.getLong(KEY_PENDING_TASK_ID, -1L)
        val sentAt = prefs.getLong(KEY_PENDING_SENT_AT, -1L)
        return if (taskId > 0L && sentAt > 0L) PendingNudge(taskId, sentAt) else null
    }

    @Synchronized
    fun consumePendingNudge(context: Context, expectedTaskId: Long? = null): PendingNudge? {
        val current = getPendingNudge(context) ?: return null
        if (expectedTaskId != null && current.taskId != expectedTaskId) {
            return null
        }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(KEY_PENDING_TASK_ID)
            .remove(KEY_PENDING_SENT_AT)
            .apply()
        return current
    }
}
