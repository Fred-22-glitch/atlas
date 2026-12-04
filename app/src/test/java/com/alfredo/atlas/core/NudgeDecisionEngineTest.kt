package com.alfredo.atlas.core

import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.RoutineWindowStats
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NudgeDecisionEngineTest {

    private val engine = NudgeDecisionEngine()
    private val baseNow = 1_700_000_000_000L

    @Test
    fun enforcesGlobalCooldownOfFifteenMinutes() {
        val task = sampleTask(id = 1, urgency = 3, status = TaskStatus.INTERRUPTED)

        val blocked = engine.decide(
            tasks = listOf(task),
            nowMillis = baseNow,
            isHomeWifi = true,
            routineStats = RoutineWindowStats(0, 0),
            lastGlobalNudgeAtMillis = baseNow - (14 * 60_000L)
        )
        assertNull(blocked)

        val allowed = engine.decide(
            tasks = listOf(task),
            nowMillis = baseNow,
            isHomeWifi = true,
            routineStats = RoutineWindowStats(0, 0),
            lastGlobalNudgeAtMillis = baseNow - (15 * 60_000L)
        )
        assertNotNull(allowed)
        assertEquals(1L, allowed?.task?.id)
    }

    @Test
    fun enforcesPerTaskCooldownOfFortyFiveMinutes() {
        val task = sampleTask(
            id = 2,
            urgency = 2,
            contextTag = ContextTag.HOME,
            lastNudgedAt = baseNow - (44 * 60_000L)
        )

        val blocked = engine.decide(
            tasks = listOf(task),
            nowMillis = baseNow,
            isHomeWifi = true,
            routineStats = RoutineWindowStats(0, 0),
            lastGlobalNudgeAtMillis = null
        )
        assertNull(blocked)

        val allowed = engine.decide(
            tasks = listOf(task.copy(lastNudgedAt = baseNow - (45 * 60_000L))),
            nowMillis = baseNow,
            isHomeWifi = true,
            routineStats = RoutineWindowStats(0, 0),
            lastGlobalNudgeAtMillis = null
        )
        assertNotNull(allowed)
    }

    @Test
    fun coldStartDoesNotSuppressBeforeFiveSamples() {
        val normalTask = sampleTask(id = 3, urgency = 2, contextTag = ContextTag.HOME)
        val coldStats = RoutineWindowStats(acceptedCount = 0, ignoredCount = 4)

        val decision = engine.decide(
            tasks = listOf(normalTask),
            nowMillis = baseNow,
            isHomeWifi = true,
            routineStats = coldStats,
            lastGlobalNudgeAtMillis = null
        )
        assertNotNull(decision)
    }

    @Test
    fun suppressesNormalNudgesBelowTwentyFivePercentAfterFiveSamplesExceptCriticalOrInterrupted() {
        val normalTask = sampleTask(id = 4, urgency = 2, contextTag = ContextTag.HOME)
        val interruptedTask = sampleTask(
            id = 5,
            urgency = 2,
            status = TaskStatus.INTERRUPTED,
            contextTag = ContextTag.ANY
        )
        val criticalTask = sampleTask(id = 6, urgency = 3, contextTag = ContextTag.ANY)
        val lowAcceptanceStats = RoutineWindowStats(acceptedCount = 1, ignoredCount = 4) // 20%

        val suppressed = engine.decide(
            tasks = listOf(normalTask),
            nowMillis = baseNow,
            isHomeWifi = true,
            routineStats = lowAcceptanceStats,
            lastGlobalNudgeAtMillis = null
        )
        assertNull(suppressed)

        val interruptedAllowed = engine.decide(
            tasks = listOf(normalTask, interruptedTask),
            nowMillis = baseNow,
            isHomeWifi = true,
            routineStats = lowAcceptanceStats,
            lastGlobalNudgeAtMillis = null
        )
        assertEquals(5L, interruptedAllowed?.task?.id)

        val criticalAllowed = engine.decide(
            tasks = listOf(normalTask, criticalTask),
            nowMillis = baseNow,
            isHomeWifi = true,
            routineStats = lowAcceptanceStats,
            lastGlobalNudgeAtMillis = null
        )
        assertEquals(6L, criticalAllowed?.task?.id)
    }

    @Test
    fun contextAffinityFavorsPcAtHomeAndOutsideAwayFromHome() {
        val pcTask = sampleTask(id = 10, urgency = 2, contextTag = ContextTag.PC)
        val outsideTask = sampleTask(id = 11, urgency = 2, contextTag = ContextTag.OUTSIDE)

        val atHome = engine.decide(
            tasks = listOf(pcTask, outsideTask),
            nowMillis = baseNow,
            isHomeWifi = true,
            routineStats = RoutineWindowStats(0, 0),
            lastGlobalNudgeAtMillis = null
        )
        assertEquals(10L, atHome?.task?.id)

        val away = engine.decide(
            tasks = listOf(pcTask, outsideTask),
            nowMillis = baseNow,
            isHomeWifi = false,
            routineStats = RoutineWindowStats(0, 0),
            lastGlobalNudgeAtMillis = null
        )
        assertEquals(11L, away?.task?.id)
    }

    @Test
    fun interruptedBonusAndAgingAndAntiSpamPenaltyFollowFormula() {
        // Urgency 1 (25) + 15h aging (+30) = 55 >= 50
        val agedLowTask = sampleTask(
            id = 20,
            urgency = 1,
            contextTag = ContextTag.ANY,
            createdAt = baseNow - (15L * 3_600_000L)
        )
        assertEquals(55, engine.calculateScore(agedLowTask, baseNow, isHomeWifi = false))

        // Aging capped at 24h (+48): Urgency 1 (25) + 48 = 73 even after 50h
        val veryOldTask = agedLowTask.copy(createdAt = baseNow - (50L * 3_600_000L))
        assertEquals(73, engine.calculateScore(veryOldTask, baseNow, isHomeWifi = false))

        // Progressive penalty (-15 per ignored nudge) drops urgency 2 home task (50 + 20 = 70) below 50 after 2 nudges (70 - 30 = 40)
        val ignoredTwice = sampleTask(id = 21, urgency = 2, contextTag = ContextTag.HOME, nudgeCount = 2)
        assertEquals(40, engine.calculateScore(ignoredTwice, baseNow, isHomeWifi = true))
        val skipped = engine.decide(
            tasks = listOf(ignoredTwice),
            nowMillis = baseNow,
            isHomeWifi = true,
            routineStats = RoutineWindowStats(0, 0),
            lastGlobalNudgeAtMillis = null
        )
        assertNull(skipped)
    }

    @Test
    fun skipsSnoozedTasksUntilSnoozeExpires() {
        val snoozed = sampleTask(
            id = 30,
            urgency = 3,
            status = TaskStatus.SNOOZED,
            snoozedUntil = baseNow + 60_000L
        )
        assertNull(
            engine.decide(
                tasks = listOf(snoozed),
                nowMillis = baseNow,
                isHomeWifi = true,
                routineStats = RoutineWindowStats(0, 0),
                lastGlobalNudgeAtMillis = null
            )
        )

        val expired = snoozed.copy(snoozedUntil = baseNow)
        val decision = engine.decide(
            tasks = listOf(expired),
            nowMillis = baseNow,
            isHomeWifi = true,
            routineStats = RoutineWindowStats(0, 0),
            lastGlobalNudgeAtMillis = null
        )
        assertEquals(30L, decision?.task?.id)
    }

    private fun sampleTask(
        id: Long,
        urgency: Int = 2,
        status: TaskStatus = TaskStatus.OPEN,
        contextTag: ContextTag = ContextTag.ANY,
        createdAt: Long = baseNow,
        lastNudgedAt: Long? = null,
        snoozedUntil: Long? = null,
        nudgeCount: Int = 0
    ): Task = Task(
        id = id,
        title = "Tarefa $id",
        rawInput = "Tarefa $id",
        contextTag = contextTag,
        urgency = urgency,
        status = status,
        nudgeText = "Lembrete curto $id.",
        createdAt = createdAt,
        lastNudgedAt = lastNudgedAt,
        snoozedUntil = snoozedUntil,
        nudgeCount = nudgeCount
    )
}
