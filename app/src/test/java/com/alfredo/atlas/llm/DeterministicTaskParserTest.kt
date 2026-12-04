package com.alfredo.atlas.llm

import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeterministicTaskParserTest {

    private val parser = DeterministicTaskParser()

    @Test
    fun parsesHomeKeyReminder() {
        val draft = parser.parseSync("Lembra de guardar a chave na mochila")

        assertEquals("Guardar a chave na mochila", draft.title)
        assertEquals(ContextTag.HOME, draft.contextTag)
        assertEquals(2, draft.urgency)
        assertEquals(TaskStatus.OPEN, draft.status)
        assertEquals(0, draft.delayMinutes)
    }

    @Test
    fun parsesPcProjectReminder() {
        val draft = parser.parseSync("Lembra de atualizar o projeto Station Notes")

        assertEquals("Atualizar o projeto Station Notes", draft.title)
        assertEquals(ContextTag.PC, draft.contextTag)
        assertEquals(2, draft.urgency)
    }

    @Test
    fun prioritizesPcOverHomeWhenCleaningServerPc() {
        val draft = parser.parseSync("Lembra de limpar o PC do servidor")

        assertEquals(ContextTag.PC, draft.contextTag)
        assertEquals(2, draft.urgency)
    }

    @Test
    fun parsesQuickMessageToAdvisor() {
        val draft = parser.parseSync("Tenho que mandar mensagem para a orientadora")

        assertEquals("Mandar mensagem para a orientadora", draft.title)
        assertEquals(ContextTag.QUICK, draft.contextTag)
        assertEquals(2, draft.urgency)
    }

    @Test
    fun parsesQuickImportantCollegeEmail() {
        val draft = parser.parseSync("Checar e-mail importante da faculdade")

        assertEquals(ContextTag.QUICK, draft.contextTag)
        assertEquals(2, draft.urgency)
    }

    @Test
    fun parsesInterruptedTaskWithMaxUrgency() {
        val draft = parser.parseSync("Tive que parar no meio do relatório por uma emergência, retomar depois")

        assertEquals(TaskStatus.INTERRUPTED, draft.status)
        assertEquals(3, draft.urgency)
    }

    @Test
    fun parsesExplicitDelayIntoSnoozedTask() {
        val now = 1_700_000_000_000L
        val draft = parser.parseSync("Estou ocupado agora, lembra de pagar a conta daqui 30 minutos")
        val task = draft.toTask(now)

        assertEquals(30, draft.delayMinutes)
        assertEquals(TaskStatus.SNOOZED, task.status)
        assertEquals(now + 30 * 60_000L, task.snoozedUntil)
        assertNotNull(task.nudgeText)
    }

    @Test
    fun parsesOutsideErrand() {
        val draft = parser.parseSync("Passar na farmácia comprar remédio")

        assertEquals(ContextTag.OUTSIDE, draft.contextTag)
    }

    @Test
    fun generatedNudgeNeverExceedsEighteenWords() {
        val longTitle = "Atualizar o projeto Station Notes e validar todas as anotações pendentes"
        val draft = parser.parseSync("Lembra de $longTitle")
        val words = draft.nudgeText.orEmpty().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

        assertTrue("Esperado <= 18 palavras, obtido ${words.size}", words.size <= DeterministicNudgeGenerator.MAX_WORDS)
        assertTrue(draft.title.length <= 60)
    }
}
