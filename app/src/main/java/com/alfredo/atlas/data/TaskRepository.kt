package com.alfredo.atlas.data

import android.content.ContentValues
import android.database.Cursor
import com.alfredo.atlas.data.AtlasDbContract.TasksTable

class TaskRepository(private val dbHelper: AtlasDbHelper) {

    fun insert(task: Task): Long {
        val values = ContentValues().apply {
            put(TasksTable.COL_TITLE, task.title)
            put(TasksTable.COL_RAW_INPUT, task.rawInput)
            put(TasksTable.COL_CONTEXT_TAG, task.contextTag.dbValue)
            put(TasksTable.COL_URGENCY, task.urgency)
            put(TasksTable.COL_STATUS, task.status.dbValue)
            if (task.nudgeText != null) {
                put(TasksTable.COL_NUDGE_TEXT, task.nudgeText)
            } else {
                putNull(TasksTable.COL_NUDGE_TEXT)
            }
            put(TasksTable.COL_CREATED_AT, task.createdAt)
            if (task.lastNudgedAt != null) {
                put(TasksTable.COL_LAST_NUDGED_AT, task.lastNudgedAt)
            } else {
                putNull(TasksTable.COL_LAST_NUDGED_AT)
            }
            if (task.snoozedUntil != null) {
                put(TasksTable.COL_SNOOZED_UNTIL, task.snoozedUntil)
            } else {
                putNull(TasksTable.COL_SNOOZED_UNTIL)
            }
            put(TasksTable.COL_NUDGE_COUNT, task.nudgeCount)
        }
        return dbHelper.writableDatabase.insertOrThrow(TasksTable.TABLE_NAME, null, values)
    }

    fun getById(id: Long): Task? {
        dbHelper.readableDatabase.query(
            TasksTable.TABLE_NAME,
            null,
            "${TasksTable.COL_ID} = ?",
            arrayOf(id.toString()),
            null,
            null,
            null
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.toTask() else null
        }
    }

    fun getActiveTasks(): List<Task> {
        val result = mutableListOf<Task>()
        dbHelper.readableDatabase.query(
            TasksTable.TABLE_NAME,
            null,
            "${TasksTable.COL_STATUS} != ?",
            arrayOf(TaskStatus.DONE.dbValue),
            null,
            null,
            "CASE WHEN ${TasksTable.COL_STATUS} = '${TaskStatus.INTERRUPTED.dbValue}' THEN 0 ELSE 1 END ASC, " +
                "${TasksTable.COL_URGENCY} DESC, ${TasksTable.COL_CREATED_AT} ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(cursor.toTask())
            }
        }
        return result
    }

    fun getAllTasks(): List<Task> {
        val result = mutableListOf<Task>()
        dbHelper.readableDatabase.query(
            TasksTable.TABLE_NAME,
            null,
            null,
            null,
            null,
            null,
            "${TasksTable.COL_CREATED_AT} DESC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(cursor.toTask())
            }
        }
        return result
    }

    fun countActiveTasks(): Int {
        dbHelper.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM ${TasksTable.TABLE_NAME} WHERE ${TasksTable.COL_STATUS} != ?",
            arrayOf(TaskStatus.DONE.dbValue)
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    fun updateStatus(taskId: Long, status: TaskStatus, snoozedUntil: Long? = null): Int {
        val values = ContentValues().apply {
            put(TasksTable.COL_STATUS, status.dbValue)
            if (snoozedUntil != null) {
                put(TasksTable.COL_SNOOZED_UNTIL, snoozedUntil)
            } else {
                putNull(TasksTable.COL_SNOOZED_UNTIL)
            }
        }
        return dbHelper.writableDatabase.update(
            TasksTable.TABLE_NAME,
            values,
            "${TasksTable.COL_ID} = ?",
            arrayOf(taskId.toString())
        )
    }

    fun updateEnrichedFields(
        taskId: Long,
        title: String,
        contextTag: ContextTag,
        urgency: Int,
        nudgeText: String?
    ): Int {
        val values = ContentValues().apply {
            put(TasksTable.COL_TITLE, Task.sanitizeTitle(title))
            put(TasksTable.COL_CONTEXT_TAG, contextTag.dbValue)
            put(TasksTable.COL_URGENCY, Task.clampUrgency(urgency))
            if (!nudgeText.isNullOrBlank()) {
                put(TasksTable.COL_NUDGE_TEXT, nudgeText)
            }
        }
        return dbHelper.writableDatabase.update(
            TasksTable.TABLE_NAME,
            values,
            "${TasksTable.COL_ID} = ? AND ${TasksTable.COL_STATUS} != ?",
            arrayOf(taskId.toString(), TaskStatus.DONE.dbValue)
        )
    }

    fun updateScheduleAndContext(
        taskId: Long,
        title: String? = null,
        contextTag: ContextTag? = null,
        urgency: Int? = null,
        status: TaskStatus,
        snoozedUntil: Long?,
        nudgeText: String? = null
    ): Int {
        val values = ContentValues().apply {
            if (!title.isNullOrBlank()) {
                put(TasksTable.COL_TITLE, Task.sanitizeTitle(title))
            }
            if (contextTag != null) {
                put(TasksTable.COL_CONTEXT_TAG, contextTag.dbValue)
            }
            if (urgency != null) {
                put(TasksTable.COL_URGENCY, Task.clampUrgency(urgency))
            }
            put(TasksTable.COL_STATUS, status.dbValue)
            if (snoozedUntil != null) {
                put(TasksTable.COL_SNOOZED_UNTIL, snoozedUntil)
            } else {
                putNull(TasksTable.COL_SNOOZED_UNTIL)
            }
            if (!nudgeText.isNullOrBlank()) {
                put(TasksTable.COL_NUDGE_TEXT, nudgeText)
            }
        }
        return dbHelper.writableDatabase.update(
            TasksTable.TABLE_NAME,
            values,
            "${TasksTable.COL_ID} = ?",
            arrayOf(taskId.toString())
        )
    }

    fun getFutureScheduledTasks(nowMillis: Long): List<Task> {
        val result = mutableListOf<Task>()
        dbHelper.readableDatabase.query(
            TasksTable.TABLE_NAME,
            null,
            "${TasksTable.COL_STATUS} != ? AND ${TasksTable.COL_SNOOZED_UNTIL} IS NOT NULL AND ${TasksTable.COL_SNOOZED_UNTIL} > ?",
            arrayOf(TaskStatus.DONE.dbValue, nowMillis.toString()),
            null,
            null,
            "${TasksTable.COL_SNOOZED_UNTIL} ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(cursor.toTask())
            }
        }
        return result
    }

    fun markNudged(taskId: Long, nudgedAt: Long): Int {
        val db = dbHelper.writableDatabase
        db.execSQL(
            """
            UPDATE ${TasksTable.TABLE_NAME}
            SET ${TasksTable.COL_LAST_NUDGED_AT} = ?,
                ${TasksTable.COL_NUDGE_COUNT} = ${TasksTable.COL_NUDGE_COUNT} + 1
            WHERE ${TasksTable.COL_ID} = ?
            """.trimIndent(),
            arrayOf<Any>(nudgedAt, taskId)
        )
        return 1
    }

    fun getLastGlobalNudgeTimestamp(): Long? {
        dbHelper.readableDatabase.rawQuery(
            "SELECT MAX(${TasksTable.COL_LAST_NUDGED_AT}) FROM ${TasksTable.TABLE_NAME}",
            null
        ).use { cursor ->
            return if (cursor.moveToFirst() && !cursor.isNull(0)) {
                cursor.getLong(0)
            } else {
                null
            }
        }
    }

    fun delete(taskId: Long): Int {
        return dbHelper.writableDatabase.delete(
            TasksTable.TABLE_NAME,
            "${TasksTable.COL_ID} = ?",
            arrayOf(taskId.toString())
        )
    }

    private fun Cursor.toTask(): Task {
        val nudgeTextIdx = getColumnIndexOrThrow(TasksTable.COL_NUDGE_TEXT)
        val lastNudgedIdx = getColumnIndexOrThrow(TasksTable.COL_LAST_NUDGED_AT)
        val snoozedIdx = getColumnIndexOrThrow(TasksTable.COL_SNOOZED_UNTIL)

        return Task(
            id = getLong(getColumnIndexOrThrow(TasksTable.COL_ID)),
            title = getString(getColumnIndexOrThrow(TasksTable.COL_TITLE)),
            rawInput = getString(getColumnIndexOrThrow(TasksTable.COL_RAW_INPUT)),
            contextTag = ContextTag.fromDbValue(getString(getColumnIndexOrThrow(TasksTable.COL_CONTEXT_TAG))),
            urgency = getInt(getColumnIndexOrThrow(TasksTable.COL_URGENCY)),
            status = TaskStatus.fromDbValue(getString(getColumnIndexOrThrow(TasksTable.COL_STATUS))),
            nudgeText = if (isNull(nudgeTextIdx)) null else getString(nudgeTextIdx),
            createdAt = getLong(getColumnIndexOrThrow(TasksTable.COL_CREATED_AT)),
            lastNudgedAt = if (isNull(lastNudgedIdx)) null else getLong(lastNudgedIdx),
            snoozedUntil = if (isNull(snoozedIdx)) null else getLong(snoozedIdx),
            nudgeCount = getInt(getColumnIndexOrThrow(TasksTable.COL_NUDGE_COUNT))
        )
    }
}
