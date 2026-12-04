package com.alfredo.atlas.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.alfredo.atlas.data.AtlasDbContract.ChatMessagesTable
import com.alfredo.atlas.data.AtlasDbContract.RoutineSignalsTable
import com.alfredo.atlas.data.AtlasDbContract.TasksTable

class AtlasDbHelper(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    AtlasDbContract.DATABASE_NAME,
    null,
    AtlasDbContract.DATABASE_VERSION
) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE ${TasksTable.TABLE_NAME} (
                ${TasksTable.COL_ID} INTEGER PRIMARY KEY AUTOINCREMENT,
                ${TasksTable.COL_TITLE} TEXT NOT NULL,
                ${TasksTable.COL_RAW_INPUT} TEXT NOT NULL,
                ${TasksTable.COL_CONTEXT_TAG} TEXT NOT NULL,
                ${TasksTable.COL_URGENCY} INTEGER NOT NULL CHECK (${TasksTable.COL_URGENCY} BETWEEN 1 AND 3),
                ${TasksTable.COL_STATUS} TEXT NOT NULL,
                ${TasksTable.COL_NUDGE_TEXT} TEXT,
                ${TasksTable.COL_CREATED_AT} INTEGER NOT NULL,
                ${TasksTable.COL_LAST_NUDGED_AT} INTEGER,
                ${TasksTable.COL_SNOOZED_UNTIL} INTEGER,
                ${TasksTable.COL_NUDGE_COUNT} INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE ${RoutineSignalsTable.TABLE_NAME} (
                ${RoutineSignalsTable.COL_ID} INTEGER PRIMARY KEY AUTOINCREMENT,
                ${RoutineSignalsTable.COL_TIMESTAMP} INTEGER NOT NULL,
                ${RoutineSignalsTable.COL_HOUR_OF_DAY} INTEGER NOT NULL CHECK (${RoutineSignalsTable.COL_HOUR_OF_DAY} BETWEEN 0 AND 23),
                ${RoutineSignalsTable.COL_DAY_OF_WEEK} INTEGER NOT NULL CHECK (${RoutineSignalsTable.COL_DAY_OF_WEEK} BETWEEN 1 AND 7),
                ${RoutineSignalsTable.COL_IS_HOME_WIFI} INTEGER NOT NULL CHECK (${RoutineSignalsTable.COL_IS_HOME_WIFI} IN (0, 1)),
                ${RoutineSignalsTable.COL_EVENT_TYPE} TEXT NOT NULL,
                ${RoutineSignalsTable.COL_TASK_ID} INTEGER,
                FOREIGN KEY (${RoutineSignalsTable.COL_TASK_ID})
                    REFERENCES ${TasksTable.TABLE_NAME}(${TasksTable.COL_ID})
                    ON DELETE SET NULL
            )
            """.trimIndent()
        )

        createChatMessagesTable(db)

        db.execSQL(
            """
            CREATE INDEX idx_tasks_status_snoozed
            ON ${TasksTable.TABLE_NAME} (${TasksTable.COL_STATUS}, ${TasksTable.COL_SNOOZED_UNTIL})
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE INDEX idx_routine_signals_slot
            ON ${RoutineSignalsTable.TABLE_NAME} (
                ${RoutineSignalsTable.COL_DAY_OF_WEEK},
                ${RoutineSignalsTable.COL_HOUR_OF_DAY},
                ${RoutineSignalsTable.COL_EVENT_TYPE}
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE INDEX idx_routine_signals_timestamp
            ON ${RoutineSignalsTable.TABLE_NAME} (${RoutineSignalsTable.COL_TIMESTAMP})
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createChatMessagesTable(db)
        }
    }

    private fun createChatMessagesTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ${ChatMessagesTable.TABLE_NAME} (
                ${ChatMessagesTable.COL_ID} INTEGER PRIMARY KEY AUTOINCREMENT,
                ${ChatMessagesTable.COL_ROLE} TEXT NOT NULL,
                ${ChatMessagesTable.COL_CONTENT} TEXT NOT NULL,
                ${ChatMessagesTable.COL_ACTION_SUMMARY} TEXT,
                ${ChatMessagesTable.COL_RELATED_TASK_ID} INTEGER,
                ${ChatMessagesTable.COL_TIMESTAMP} INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_chat_messages_timestamp
            ON ${ChatMessagesTable.TABLE_NAME} (${ChatMessagesTable.COL_TIMESTAMP})
            """.trimIndent()
        )
    }
}
