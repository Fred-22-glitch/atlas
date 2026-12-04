package com.alfredo.atlas.data

object AtlasDbContract {
    const val DATABASE_NAME = "atlas.db"
    const val DATABASE_VERSION = 2

    object TasksTable {
        const val TABLE_NAME = "tasks"
        const val COL_ID = "id"
        const val COL_TITLE = "title"
        const val COL_RAW_INPUT = "raw_input"
        const val COL_CONTEXT_TAG = "context_tag"
        const val COL_URGENCY = "urgency"
        const val COL_STATUS = "status"
        const val COL_NUDGE_TEXT = "nudge_text"
        const val COL_CREATED_AT = "created_at"
        const val COL_LAST_NUDGED_AT = "last_nudged_at"
        const val COL_SNOOZED_UNTIL = "snoozed_until"
        const val COL_NUDGE_COUNT = "nudge_count"
    }

    object RoutineSignalsTable {
        const val TABLE_NAME = "routine_signals"
        const val COL_ID = "id"
        const val COL_TIMESTAMP = "timestamp"
        const val COL_HOUR_OF_DAY = "hour_of_day"
        const val COL_DAY_OF_WEEK = "day_of_week"
        const val COL_IS_HOME_WIFI = "is_home_wifi"
        const val COL_EVENT_TYPE = "event_type"
        const val COL_TASK_ID = "task_id"
    }

    object ChatMessagesTable {
        const val TABLE_NAME = "chat_messages"
        const val COL_ID = "id"
        const val COL_ROLE = "role"
        const val COL_CONTENT = "content"
        const val COL_ACTION_SUMMARY = "action_summary"
        const val COL_RELATED_TASK_ID = "related_task_id"
        const val COL_TIMESTAMP = "timestamp"
    }
}
