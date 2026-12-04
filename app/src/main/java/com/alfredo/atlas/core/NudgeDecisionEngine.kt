package com.alfredo.atlas.core

import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.RoutineWindowStats
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskStatus
import com.alfredo.atlas.llm.DeterministicNudgeGenerator

data class NudgeDecision(
    val task: Task,
    val score: Int,
    val message: String
)

class NudgeDecisionEngine {

    fun decide(
        tasks: List<Task>,
        nowMillis: Long,
        isHomeWifi: Boolean,
        routineStats: RoutineWindowStats,
        lastGlobalNudgeAtMillis: Long?
    ): NudgeDecision? {
        if (tasks.isEmpty()) return null

        // Cooldown global mínimo de 15 minutos entre quaisquer cutucadas.
        if (isWithinCooldown(lastGlobalNudgeAtMillis, nowMillis, GLOBAL_COOLDOWN_MS)) {
            return null
        }

        val suppressNormalNudges = shouldSuppressNormalNudges(routineStats)

        val bestCandidate = tasks
            .asSequence()
            .filter { task -> isEligible(task, nowMillis, suppressNormalNudges) }
            .map { task -> task to calculateScore(task, nowMillis, isHomeWifi) }
            .filter { (_, score) -> score >= SCORE_THRESHOLD }
            .sortedWith(
                compareByDescending<Pair<Task, Int>> { it.second }
                    .thenByDescending { it.first.status == TaskStatus.INTERRUPTED }
                    .thenByDescending { it.first.urgency }
                    .thenBy { it.first.createdAt }
            )
            .firstOrNull()
            ?: return null

        val (bestTask, score) = bestCandidate
        val message = bestTask.nudgeText
            ?.takeIf { it.isNotBlank() }
            ?: DeterministicNudgeGenerator.generate(
                title = bestTask.title,
                contextTag = bestTask.contextTag,
                status = bestTask.status
            )

        return NudgeDecision(
            task = bestTask,
            score = score,
            message = message
        )
    }

    fun shouldSuppressNormalNudges(stats: RoutineWindowStats): Boolean {
        return stats.totalSamples >= MIN_ROUTINE_SAMPLES &&
            stats.acceptanceRate < MIN_ACCEPTANCE_RATE
    }

    fun calculateScore(
        task: Task,
        nowMillis: Long,
        isHomeWifi: Boolean
    ): Int {
        var score = task.urgency * URGENCY_WEIGHT

        if (task.status == TaskStatus.INTERRUPTED) {
            score += INTERRUPTED_BONUS
        }

        score += contextAffinityScore(task.contextTag, isHomeWifi)

        val waitingHours = ((nowMillis - task.createdAt).coerceAtLeast(0L) / MILLIS_PER_HOUR)
            .coerceAtMost(MAX_AGING_HOURS)
            .toInt()
        score += waitingHours * AGING_POINTS_PER_HOUR

        score -= task.nudgeCount * IGNORED_NUDGE_PENALTY

        return score
    }

    private fun isEligible(
        task: Task,
        nowMillis: Long,
        suppressNormalNudges: Boolean
    ): Boolean {
        if (task.status == TaskStatus.DONE) return false

        val snoozedUntil = task.snoozedUntil
        if (snoozedUntil != null && nowMillis < snoozedUntil) {
            return false
        }

        if (isWithinCooldown(task.lastNudgedAt, nowMillis, TASK_COOLDOWN_MS)) {
            return false
        }

        if (suppressNormalNudges) {
            val isPriorityOverride =
                task.urgency >= Task.MAX_URGENCY || task.status == TaskStatus.INTERRUPTED
            if (!isPriorityOverride) return false
        }

        return true
    }

    private fun contextAffinityScore(tag: ContextTag, isHomeWifi: Boolean): Int {
        return when (tag) {
            ContextTag.HOME, ContextTag.PC -> if (isHomeWifi) CONTEXT_MATCH_BONUS else CONTEXT_MISMATCH_PENALTY
            ContextTag.OUTSIDE -> if (isHomeWifi) CONTEXT_MISMATCH_PENALTY else CONTEXT_MATCH_BONUS
            ContextTag.QUICK -> QUICK_CONTEXT_BONUS
            ContextTag.ANY -> 0
        }
    }

    private fun isWithinCooldown(
        lastTimestampMillis: Long?,
        nowMillis: Long,
        cooldownMs: Long
    ): Boolean {
        if (lastTimestampMillis == null) return false
        val elapsed = nowMillis - lastTimestampMillis
        return elapsed in 0L until cooldownMs
    }

    companion object {
        const val MIN_ROUTINE_SAMPLES = 5
        const val MIN_ACCEPTANCE_RATE = 0.25

        const val URGENCY_WEIGHT = 25
        const val INTERRUPTED_BONUS = 40
        const val CONTEXT_MATCH_BONUS = 20
        const val CONTEXT_MISMATCH_PENALTY = -25
        const val QUICK_CONTEXT_BONUS = 5
        const val AGING_POINTS_PER_HOUR = 2
        const val MAX_AGING_HOURS = 24L
        const val IGNORED_NUDGE_PENALTY = 15
        const val SCORE_THRESHOLD = 50

        const val TASK_COOLDOWN_MS = 45L * 60_000L
        const val GLOBAL_COOLDOWN_MS = 15L * 60_000L
        private const val MILLIS_PER_HOUR = 3_600_000L
    }
}
