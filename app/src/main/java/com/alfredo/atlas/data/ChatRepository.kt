package com.alfredo.atlas.data

import android.content.ContentValues
import android.database.Cursor
import com.alfredo.atlas.data.AtlasDbContract.ChatMessagesTable

class ChatRepository(private val dbHelper: AtlasDbHelper) {

    fun insert(message: ChatMessage): Long {
        val values = ContentValues().apply {
            put(ChatMessagesTable.COL_ROLE, message.role.dbValue)
            put(ChatMessagesTable.COL_CONTENT, message.content)
            if (message.actionSummary != null) {
                put(ChatMessagesTable.COL_ACTION_SUMMARY, message.actionSummary)
            } else {
                putNull(ChatMessagesTable.COL_ACTION_SUMMARY)
            }
            if (message.relatedTaskId != null) {
                put(ChatMessagesTable.COL_RELATED_TASK_ID, message.relatedTaskId)
            } else {
                putNull(ChatMessagesTable.COL_RELATED_TASK_ID)
            }
            put(ChatMessagesTable.COL_TIMESTAMP, message.timestamp)
        }
        return dbHelper.writableDatabase.insertOrThrow(ChatMessagesTable.TABLE_NAME, null, values)
    }

    fun getRecentChronological(limit: Int = 40): List<ChatMessage> {
        val reversed = mutableListOf<ChatMessage>()
        dbHelper.readableDatabase.query(
            ChatMessagesTable.TABLE_NAME,
            null,
            null,
            null,
            null,
            null,
            "${ChatMessagesTable.COL_ID} DESC",
            limit.coerceAtLeast(1).toString()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                reversed.add(cursor.toChatMessage())
            }
        }
        return reversed.asReversed()
    }

    fun getLastFocusedTaskId(): Long? {
        dbHelper.readableDatabase.query(
            ChatMessagesTable.TABLE_NAME,
            arrayOf(ChatMessagesTable.COL_RELATED_TASK_ID),
            "${ChatMessagesTable.COL_RELATED_TASK_ID} IS NOT NULL",
            null,
            null,
            null,
            "${ChatMessagesTable.COL_ID} DESC",
            "1"
        ).use { cursor ->
            return if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
    }

    fun clearAll() {
        dbHelper.writableDatabase.delete(ChatMessagesTable.TABLE_NAME, null, null)
    }

    private fun Cursor.toChatMessage(): ChatMessage {
        val summaryIdx = getColumnIndexOrThrow(ChatMessagesTable.COL_ACTION_SUMMARY)
        val taskIdIdx = getColumnIndexOrThrow(ChatMessagesTable.COL_RELATED_TASK_ID)
        return ChatMessage(
            id = getLong(getColumnIndexOrThrow(ChatMessagesTable.COL_ID)),
            role = ChatRole.fromDbValue(getString(getColumnIndexOrThrow(ChatMessagesTable.COL_ROLE))),
            content = getString(getColumnIndexOrThrow(ChatMessagesTable.COL_CONTENT)),
            actionSummary = if (isNull(summaryIdx)) null else getString(summaryIdx),
            relatedTaskId = if (isNull(taskIdIdx)) null else getLong(taskIdIdx),
            timestamp = getLong(getColumnIndexOrThrow(ChatMessagesTable.COL_TIMESTAMP))
        )
    }
}
