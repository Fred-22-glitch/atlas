package com.alfredo.atlas.ai

import com.alfredo.atlas.data.ChatMessage
import com.alfredo.atlas.data.ChatRole
import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.diagnostics.AtlasLogger
import com.alfredo.atlas.diagnostics.LogCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class AtlasAssistantProtocolTest {

    @Test
    fun parsesSpokenReplyAndMultipleStructuredActionsWhileStrippingThinkBlock() {
        val rawModelOutput = """
            <think>vou criar academia e reagendar servidor</think>
            Anotei a academia e deixei o servidor para quando você estiver em casa. Quer que eu marque a academia às 19:00?
            <action>{"op":"create","title":"Ir na academia","time":"clear","context":"outside","urgency":2}</action>
            <action>{"op":"reschedule","id":7,"time":"clear","context":"home"}</action>
        """.trimIndent()

        val parsed = AtlasAssistantProtocol.parseModelTurn(rawModelOutput)

        assertNotNull(parsed)
        assertEquals(
            "Anotei a academia e deixei o servidor para quando você estiver em casa. Quer que eu marque a academia às 19:00?",
            parsed?.spokenReply
        )
        assertTrue(parsed!!.expectFollowUp)
        assertEquals(2, parsed.actions.size)
        assertEquals("create", parsed.actions[0].op)
        assertEquals("Ir na academia", parsed.actions[0].title)
        assertEquals(ContextTag.OUTSIDE, parsed.actions[0].contextTag)
        assertEquals("reschedule", parsed.actions[1].op)
        assertEquals(7L, parsed.actions[1].taskId)
        assertEquals(ContextTag.HOME, parsed.actions[1].contextTag)
    }

    @Test
    fun buildsSystemAndConversationPromptsWithFocusedTaskMarker() {
        val now = 1_764_871_200_000L
        val tasks = listOf(
            Task(
                id = 42,
                title = "Ir na academia",
                rawInput = "Ir na academia hoje",
                contextTag = ContextTag.OUTSIDE,
                urgency = 2,
                createdAt = now
            )
        )
        val sys = AtlasAssistantProtocol.buildSystemPrompt(
            nowMillis = now,
            isHomeWifi = false,
            activeTasks = tasks,
            focusedTaskId = 42L,
            zoneId = ZoneOffset.UTC
        )
        assertTrue(sys.contains("[EM FOCO NA CONVERSA]"))
        assertTrue(sys.contains("id=42"))

        val history = listOf(
            ChatMessage(1, ChatRole.USER, "Preciso ir na academia hoje", null, 42L, now),
            ChatMessage(2, ChatRole.ASSISTANT, "Quer marcar às 18:00?", null, 42L, now + 1000)
        )
        val usr = AtlasAssistantProtocol.buildUserConversationPrompt(history, "Coloca às 19:30")
        assertTrue(usr.startsWith("/no_think"))
        assertTrue(usr.contains("Coloca às 19:30"))
    }

    @Test
    fun structuredLoggerRecordsAndExportsCleanly() {
        AtlasLogger.clear()
        AtlasLogger.info(LogCategory.AI, "Teste de inferência concluído", durationMs = 128L)
        val exported = AtlasLogger.exportAllText()

        assertTrue(exported.contains("[I/AI]"))
        assertTrue(exported.contains("(128ms)"))
        assertFalse(AtlasLogger.entries.value.isEmpty())
    }
}
