package com.alfredo.atlas.llm

import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskStatus

data class ParsedTaskDraft(
    val title: String,
    val rawInput: String,
    val contextTag: ContextTag,
    val urgency: Int,
    val status: TaskStatus,
    val delayMinutes: Int = 0,
    val scheduledAtMillis: Long? = null,
    val scheduledTimeLabel: String? = null,
    val nudgeText: String? = null
) {
    fun toTask(nowMillis: Long): Task {
        val sanitizedTitle = Task.sanitizeTitle(title)
        val clampedUrgency = Task.clampUrgency(urgency)
        val hasScheduledTime = scheduledAtMillis != null && scheduledAtMillis > nowMillis
        val effectiveStatus = when {
            status == TaskStatus.INTERRUPTED -> TaskStatus.INTERRUPTED
            hasScheduledTime || delayMinutes > 0 -> TaskStatus.SNOOZED
            else -> status
        }
        val snoozedUntil = when {
            hasScheduledTime -> scheduledAtMillis
            delayMinutes > 0 -> nowMillis + delayMinutes.toLong() * 60_000L
            else -> null
        }
        val resolvedNudge = nudgeText?.takeIf { it.isNotBlank() }
            ?: DeterministicNudgeGenerator.generate(
                title = sanitizedTitle,
                contextTag = contextTag,
                status = effectiveStatus
            )

        return Task(
            title = sanitizedTitle,
            rawInput = rawInput.trim(),
            contextTag = contextTag,
            urgency = clampedUrgency,
            status = effectiveStatus,
            nudgeText = resolvedNudge,
            createdAt = nowMillis,
            snoozedUntil = snoozedUntil
        )
    }
}

interface TaskInputParser {
    suspend fun parse(rawInput: String): ParsedTaskDraft
}
