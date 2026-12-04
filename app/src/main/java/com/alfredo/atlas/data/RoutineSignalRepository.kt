package com.alfredo.atlas.data

import android.content.ContentValues
import android.database.Cursor
import com.alfredo.atlas.data.AtlasDbContract.RoutineSignalsTable

class RoutineSignalRepository(private val dbHelper: AtlasDbHelper) {

    fun record(signal: RoutineSignal): Long {
        val values = ContentValues().apply {
            put(RoutineSignalsTable.COL_TIMESTAMP, signal.timestamp)
            put(RoutineSignalsTable.COL_HOUR_OF_DAY, signal.hourOfDay)
            put(RoutineSignalsTable.COL_DAY_OF_WEEK, signal.dayOfWeek)
            put(RoutineSignalsTable.COL_IS_HOME_WIFI, if (signal.isHomeWifi) 1 else 0)
            put(RoutineSignalsTable.COL_EVENT_TYPE, signal.eventType.dbValue)
            if (signal.taskId != null) {
                put(RoutineSignalsTable.COL_TASK_ID, signal.taskId)
            } else {
                putNull(RoutineSignalsTable.COL_TASK_ID)
            }
        }
        return dbHelper.writableDatabase.insertOrThrow(RoutineSignalsTable.TABLE_NAME, null, values)
    }

    fun countAll(): Int {
        dbHelper.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM ${RoutineSignalsTable.TABLE_NAME}",
            null
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    fun getRecent(limit: Int = 50): List<RoutineSignal> {
        val result = mutableListOf<RoutineSignal>()
        dbHelper.readableDatabase.query(
            RoutineSignalsTable.TABLE_NAME,
            null,
            null,
            null,
            null,
            null,
            "${RoutineSignalsTable.COL_TIMESTAMP} DESC",
            limit.coerceAtLeast(1).toString()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(cursor.toRoutineSignal())
            }
        }
        return result
    }

    fun getSlotStats(hourOfDay: Int, dayOfWeek: Int): RoutineWindowStats {
        require(hourOfDay in 0..23) { "hourOfDay deve estar entre 0 e 23." }
        require(dayOfWeek in 1..7) { "dayOfWeek deve estar entre 1 e 7." }

        val sql = """
            SELECT
                SUM(CASE WHEN ${RoutineSignalsTable.COL_EVENT_TYPE} = ? THEN 1 ELSE 0 END) AS accepted_count,
                SUM(CASE WHEN ${RoutineSignalsTable.COL_EVENT_TYPE} = ? THEN 1 ELSE 0 END) AS ignored_count
            FROM ${RoutineSignalsTable.TABLE_NAME}
            WHERE ${RoutineSignalsTable.COL_HOUR_OF_DAY} = ?
              AND ${RoutineSignalsTable.COL_DAY_OF_WEEK} = ?
        """.trimIndent()

        dbHelper.readableDatabase.rawQuery(
            sql,
            arrayOf(
                RoutineEventType.NUDGE_ACCEPTED.dbValue,
                RoutineEventType.NUDGE_IGNORED.dbValue,
                hourOfDay.toString(),
                dayOfWeek.toString()
            )
        ).use { cursor ->
            return if (cursor.moveToFirst()) {
                RoutineWindowStats(
                    acceptedCount = if (cursor.isNull(0)) 0 else cursor.getInt(0),
                    ignoredCount = if (cursor.isNull(1)) 0 else cursor.getInt(1)
                )
            } else {
                RoutineWindowStats(acceptedCount = 0, ignoredCount = 0)
            }
        }
    }

    private fun Cursor.toRoutineSignal(): RoutineSignal {
        val taskIdIdx = getColumnIndexOrThrow(RoutineSignalsTable.COL_TASK_ID)
        return RoutineSignal(
            id = getLong(getColumnIndexOrThrow(RoutineSignalsTable.COL_ID)),
            timestamp = getLong(getColumnIndexOrThrow(RoutineSignalsTable.COL_TIMESTAMP)),
            hourOfDay = getInt(getColumnIndexOrThrow(RoutineSignalsTable.COL_HOUR_OF_DAY)),
            dayOfWeek = getInt(getColumnIndexOrThrow(RoutineSignalsTable.COL_DAY_OF_WEEK)),
            isHomeWifi = getInt(getColumnIndexOrThrow(RoutineSignalsTable.COL_IS_HOME_WIFI)) == 1,
            eventType = RoutineEventType.fromDbValue(
                getString(getColumnIndexOrThrow(RoutineSignalsTable.COL_EVENT_TYPE))
            ),
            taskId = if (isNull(taskIdIdx)) null else getLong(taskIdIdx)
        )
    }
}
