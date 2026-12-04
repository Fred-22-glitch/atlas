package com.alfredo.atlas.llm

import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.TaskStatus
import com.alfredo.atlas.voice.VoiceResponseFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class PortugueseTimeParserTest {

    private val utc = ZoneOffset.UTC

    private fun epochAt(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute).toInstant(utc).toEpochMilli()

    @Test
    fun parsesExactUserSentenceThreeThirtyNineAfternoonAs1539() {
        val now = epochAt(2026, 12, 4, 15, 0)
        val parser = DeterministicTaskParser(clockProvider = { now }, zoneId = utc)
        val draft = parser.parseSync(
            "Me lembre de ir na academia as tres e trinta e nove da tarde",
            now
        )
        val task = draft.toTask(now)

        assertEquals("15:39", draft.scheduledTimeLabel)
        assertEquals(epochAt(2026, 12, 4, 15, 39), draft.scheduledAtMillis)
        assertEquals("Ir na academia (15:39)", draft.title)
        assertEquals(ContextTag.OUTSIDE, draft.contextTag)
        assertEquals(TaskStatus.SNOOZED, task.status)
        assertEquals(epochAt(2026, 12, 4, 15, 39), task.snoozedUntil)
        assertEquals(
            "Anotado para as 15:39: Ir na academia.",
            VoiceResponseFormatter.formatConfirmation(draft, task)
        )
    }

    @Test
    fun parsesDigitClockWithAfternoonPeriod() {
        val now = epochAt(2026, 12, 4, 14, 0)
        val extracted = PortugueseTimeParser.extract(
            "Me lembre de ir na academia às 3:39 da tarde",
            now,
            utc
        )

        assertNotNull(extracted)
        assertEquals(15, extracted?.hour24)
        assertEquals(39, extracted?.minute)
        assertEquals("15:39", extracted?.formatted24h)
    }

    @Test
    fun picksClosestUpcomingOccurrenceWhenNoPeriodSpecified() {
        // Agora são 15:35 -> "às 3 e 45" sem período = 15:45 hoje (10 min), não 03:45 amanhã!
        val afternoonNow = epochAt(2026, 12, 4, 15, 35)
        val match1 = PortugueseTimeParser.extract("Ir na academia às 3 e 45", afternoonNow, utc)
        assertEquals("15:45", match1?.formatted24h)
        assertEquals(epochAt(2026, 12, 4, 15, 45), match1?.targetEpochMillis)

        // Agora são 18:00 -> "às 8 horas" sem período = 20:00 hoje (2h), não 08:00 amanhã!
        val eveningNow = epochAt(2026, 12, 4, 18, 0)
        val match2 = PortugueseTimeParser.extract("Lembra de ligar às 8 horas", eveningNow, utc)
        assertEquals("20:00", match2?.formatted24h)
        assertEquals(epochAt(2026, 12, 4, 20, 0), match2?.targetEpochMillis)

        // Agora são 22:00 -> "às 7 horas" sem período = 07:00 amanhã (9h), não 19:00 amanhã!
        val nightNow = epochAt(2026, 12, 4, 22, 0)
        val match3 = PortugueseTimeParser.extract("Ir ao banco às 7 horas", nightNow, utc)
        assertEquals("07:00", match3?.formatted24h)
        assertEquals(epochAt(2026, 12, 5, 7, 0), match3?.targetEpochMillis)

        // Agora são 02:00 -> "às 3 e meia" sem período = 03:30 hoje (1h30), não 15:30 hoje!
        val dawnNow = epochAt(2026, 12, 4, 2, 0)
        val match4 = PortugueseTimeParser.extract("Sair às 3 e meia", dawnNow, utc)
        assertEquals("03:30", match4?.formatted24h)
        assertEquals(epochAt(2026, 12, 4, 3, 30), match4?.targetEpochMillis)
    }

    @Test
    fun leavesGymTodayWithoutFixedTimeForOpportunisticAtlasEngine() {
        val now = epochAt(2026, 12, 4, 15, 0)
        val parser = DeterministicTaskParser(clockProvider = { now }, zoneId = utc)
        val draft = parser.parseSync("Me lembre de ir na academia hoje", now)
        val task = draft.toTask(now)

        assertNull(draft.scheduledAtMillis)
        assertNull(draft.scheduledTimeLabel)
        assertEquals(0, draft.delayMinutes)
        assertEquals(TaskStatus.OPEN, task.status)
        assertNull(task.snoozedUntil)
        assertEquals(ContextTag.OUTSIDE, task.contextTag)
        assertEquals(2, task.urgency)
        assertEquals("Anotado: Ir na academia hoje.", VoiceResponseFormatter.formatConfirmation(draft, task))
    }
}
