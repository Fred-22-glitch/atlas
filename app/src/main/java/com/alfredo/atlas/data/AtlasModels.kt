package com.alfredo.atlas.data

enum class ContextTag(val dbValue: String) {
    HOME("home"),
    OUTSIDE("outside"),
    PC("pc"),
    QUICK("quick"),
    ANY("any");

    companion object {
        fun fromDbValue(value: String?): ContextTag =
            entries.firstOrNull { it.dbValue.equals(value?.trim(), ignoreCase = true) } ?: ANY
    }
}

enum class TaskStatus(val dbValue: String) {
    OPEN("open"),
    INTERRUPTED("interrupted"),
    SNOOZED("snoozed"),
    DONE("done");

    companion object {
        fun fromDbValue(value: String?): TaskStatus =
            entries.firstOrNull { it.dbValue.equals(value?.trim(), ignoreCase = true) } ?: OPEN
    }
}

enum class RoutineEventType(val dbValue: String) {
    UNLOCK("unlock"),
    WIFI_HOME_ON("wifi_home_on"),
    WIFI_HOME_OFF("wifi_home_off"),
    NUDGE_ACCEPTED("nudge_accepted"),
    NUDGE_IGNORED("nudge_ignored");

    companion object {
        fun fromDbValue(value: String?): RoutineEventType =
            entries.firstOrNull { it.dbValue.equals(value?.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException("Tipo de evento de rotina inválido: $value")
    }
}

data class Task(
    val id: Long = 0L,
    val title: String,
    val rawInput: String,
    val contextTag: ContextTag = ContextTag.ANY,
    val urgency: Int = 1,
    val status: TaskStatus = TaskStatus.OPEN,
    val nudgeText: String? = null,
    val createdAt: Long,
    val lastNudgedAt: Long? = null,
    val snoozedUntil: Long? = null,
    val nudgeCount: Int = 0
) {
    init {
        require(title.isNotBlank()) { "O título da tarefa não pode ser vazio." }
        require(title.length <= MAX_TITLE_LENGTH) {
            "O título da tarefa excede o limite de $MAX_TITLE_LENGTH caracteres."
        }
        require(urgency in MIN_URGENCY..MAX_URGENCY) {
            "A urgência deve estar entre $MIN_URGENCY e $MAX_URGENCY."
        }
        require(nudgeCount >= 0) { "nudgeCount não pode ser negativo." }
    }

    val isActive: Boolean
        get() = status != TaskStatus.DONE

    companion object {
        const val MAX_TITLE_LENGTH = 60
        const val MIN_URGENCY = 1
        const val MAX_URGENCY = 3

        fun sanitizeTitle(raw: String): String {
            val normalized = raw.trim().replace(Regex("\\s+"), " ")
            if (normalized.isEmpty()) return "Pendência sem título"
            return if (normalized.length <= MAX_TITLE_LENGTH) {
                normalized
            } else {
                normalized.take(MAX_TITLE_LENGTH - 1).trimEnd() + "…"
            }
        }

        fun clampUrgency(value: Int): Int = value.coerceIn(MIN_URGENCY, MAX_URGENCY)
    }
}

data class RoutineSignal(
    val id: Long = 0L,
    val timestamp: Long,
    val hourOfDay: Int,
    val dayOfWeek: Int,
    val isHomeWifi: Boolean,
    val eventType: RoutineEventType,
    val taskId: Long? = null
) {
    init {
        require(hourOfDay in 0..23) { "hourOfDay deve estar entre 0 e 23." }
        require(dayOfWeek in 1..7) { "dayOfWeek deve estar entre 1 e 7." }
    }
}

data class RoutineWindowStats(
    val acceptedCount: Int,
    val ignoredCount: Int
) {
    val totalSamples: Int
        get() = acceptedCount + ignoredCount

    val acceptanceRate: Double
        get() = if (totalSamples == 0) 1.0 else acceptedCount.toDouble() / totalSamples.toDouble()
}

enum class ChatRole(val dbValue: String) {
    USER("user"),
    ASSISTANT("assistant");

    companion object {
        fun fromDbValue(value: String?): ChatRole =
            entries.firstOrNull { it.dbValue.equals(value?.trim(), ignoreCase = true) } ?: ASSISTANT
    }
}

data class ChatMessage(
    val id: Long = 0L,
    val role: ChatRole,
    val content: String,
    val actionSummary: String? = null,
    val relatedTaskId: Long? = null,
    val timestamp: Long
)
