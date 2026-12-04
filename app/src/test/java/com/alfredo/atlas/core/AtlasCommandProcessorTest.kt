package com.alfredo.atlas.core

import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class AtlasCommandProcessorTest {

    private val utc = ZoneOffset.UTC
    private val processor = AtlasCommandProcessor(zoneId = utc)
    private val now = LocalDateTime.of(2026, 12, 4, 15, 0).toInstant(utc).toEpochMilli()

    private val sampleTasks = listOf(
        Task(
            id = 1,
            title = "Ir na academia (15:39)",
            rawInput = "Me lembre de ir na academia às 15:39",
            contextTag = ContextTag.OUTSIDE,
            urgency = 2,
            status = TaskStatus.SNOOZED,
            createdAt = now - 60_000L
        ),
        Task(
            id = 2,
            title = "Atualizar projeto Station Notes",
            rawInput = "Atualizar o projeto Station Notes",
            contextTag = ContextTag.PC,
            urgency = 2,
            status = TaskStatus.OPEN,
            createdAt = now - 120_000L
        )
    )

    @Test
    fun answersPendingTasksQueryConversationally() {
        val action = processor.process("O que eu tenho pra fazer?", sampleTasks, now)
        assertTrue(action is AtlasCommandAction.SpeakOnly)
        val speech = (action as AtlasCommandAction.SpeakOnly).spokenResponse
        assertTrue(speech.contains("2 pendências"))
        assertTrue(speech.contains("Ir na academia"))
    }

    @Test
    fun completesExistingTaskByVoice() {
        val action = processor.process("Já fui na academia", sampleTasks, now)
        assertTrue(action is AtlasCommandAction.CompleteTask)
        val completed = action as AtlasCommandAction.CompleteTask
        assertEquals(1L, completed.task.id)
        assertTrue(completed.spokenResponse.contains("concluída"))
    }

    @Test
    fun snoozesExistingTaskByVoice() {
        val action = processor.process("Adia a academia 1 hora", sampleTasks, now)
        assertTrue(action is AtlasCommandAction.SnoozeTask)
        val snoozed = action as AtlasCommandAction.SnoozeTask
        assertEquals(1L, snoozed.task.id)
        assertEquals(now + 60 * 60_000L, snoozed.snoozedUntilMillis)
    }

    @Test
    fun interruptsExistingTaskByVoice() {
        val action = processor.process("Tive que parar o Station Notes", sampleTasks, now)
        assertTrue(action is AtlasCommandAction.InterruptTask)
        assertEquals(2L, (action as AtlasCommandAction.InterruptTask).task.id)
    }

    @Test
    fun createsTimedAlarmOrOpportunisticTaskAppropriately() {
        val timed = processor.process(
            "Me lembre de ir na academia as tres e trinta e nove da tarde",
            emptyList(),
            now
        ) as AtlasCommandAction.CreateTask
        assertNotNull(timed.scheduleAlarmAtMillis)
        assertEquals("15:39", timed.draft.scheduledTimeLabel)

        val opportunistic = processor.process(
            "Me lembre de ir na academia hoje",
            emptyList(),
            now
        ) as AtlasCommandAction.CreateTask
        assertNull(opportunistic.scheduleAlarmAtMillis)
        assertEquals(TaskStatus.OPEN, opportunistic.taskToInsert.status)
        assertEquals(ContextTag.OUTSIDE, opportunistic.taskToInsert.contextTag)
    }
}
