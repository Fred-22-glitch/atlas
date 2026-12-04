package com.alfredo.atlas.diagnostics

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class LogLevel { INFO, WARN, ERROR }

enum class LogCategory {
    VOICE, AI, AGENDA, ALARM, WIFI, SYSTEM, TEST, UPDATER
}

data class AtlasLogEntry(
    val id: Long,
    val timestamp: Long,
    val level: LogLevel,
    val category: LogCategory,
    val message: String,
    val durationMs: Long? = null
) {
    fun formatLine(zoneId: ZoneId = ZoneId.systemDefault()): String {
        val timeStr = Instant.ofEpochMilli(timestamp)
            .atZone(zoneId)
            .format(TIME_FORMATTER)
        val dur = if (durationMs != null) " (${durationMs}ms)" else ""
        return "$timeStr [${level.name.first()}/${category.name}] $message$dur"
    }

    companion object {
        private val TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    }
}

object AtlasLogger {

    private const val MAX_MEMORY_ENTRIES = 400
    private const val MAX_LOG_FILE_BYTES = 512 * 1024L

    private val lock = Any()
    private var nextId = 1L
    private var logFile: File? = null
    private val ringBuffer = ArrayDeque<AtlasLogEntry>(MAX_MEMORY_ENTRIES)

    private val _entries = MutableStateFlow<List<AtlasLogEntry>>(emptyList())
    val entries: StateFlow<List<AtlasLogEntry>> = _entries.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            if (logFile != null) return
            val dir = File(context.applicationContext.filesDir, "logs").apply {
                if (!exists()) mkdirs()
            }
            logFile = File(dir, "atlas.log")
        }
        info(LogCategory.SYSTEM, "AtlasLogger inicializado.")
    }

    fun info(category: LogCategory, message: String, durationMs: Long? = null) {
        record(LogLevel.INFO, category, message, durationMs)
    }

    fun warn(category: LogCategory, message: String, durationMs: Long? = null) {
        record(LogLevel.WARN, category, message, durationMs)
    }

    fun error(category: LogCategory, message: String, throwable: Throwable? = null) {
        val fullMsg = if (throwable != null) {
            "$message — ${throwable.javaClass.simpleName}: ${throwable.message}"
        } else {
            message
        }
        record(LogLevel.ERROR, category, fullMsg, null)
    }

    fun clear() {
        synchronized(lock) {
            ringBuffer.clear()
            _entries.value = emptyList()
            runCatching { logFile?.writeText("") }
        }
        info(LogCategory.SYSTEM, "Logs limpos pelo usuário.")
    }

    fun exportAllText(): String {
        val snapshot = _entries.value
        if (snapshot.isEmpty()) return "Sem registros de log."
        return snapshot.joinToString("\n") { it.formatLine() }
    }

    private fun record(
        level: LogLevel,
        category: LogCategory,
        message: String,
        durationMs: Long?
    ) {
        val entry = synchronized(lock) {
            val item = AtlasLogEntry(
                id = nextId++,
                timestamp = System.currentTimeMillis(),
                level = level,
                category = category,
                message = message,
                durationMs = durationMs
            )
            if (ringBuffer.size >= MAX_MEMORY_ENTRIES) {
                ringBuffer.removeFirst()
            }
            ringBuffer.addLast(item)
            _entries.value = ringBuffer.toList().asReversed()
            appendToDiskLocked(item)
            item
        }

        runCatching {
            val tag = "Atlas/${category.name}"
            when (level) {
                LogLevel.INFO -> Log.i(tag, entry.message)
                LogLevel.WARN -> Log.w(tag, entry.message)
                LogLevel.ERROR -> Log.e(tag, entry.message)
            }
        }
    }

    private fun appendToDiskLocked(entry: AtlasLogEntry) {
        val file = logFile ?: return
        runCatching {
            if (file.exists() && file.length() > MAX_LOG_FILE_BYTES) {
                val backup = File(file.parentFile, "atlas.old.log")
                if (backup.exists()) backup.delete()
                file.renameTo(backup)
            }
            file.appendText(entry.formatLine() + "\n")
        }
    }
}
