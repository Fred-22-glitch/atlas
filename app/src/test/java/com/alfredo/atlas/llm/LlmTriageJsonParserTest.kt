package com.alfredo.atlas.llm

import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmTriageJsonParserTest {

    @Test
    fun parsesStrictValidJsonFromQwen() {
        val rawJson = """
            {"title":"Atualizar o projeto Station Notes","context_tag":"pc","urgency":2,"status":"open","delay_minutes":0}
        """.trimIndent()

        val draft = LlmTriageJsonParser.parseTriageJson(rawJson, "lembra de atualizar o projeto Station Notes")

        assertNotNull(draft)
        assertEquals("Atualizar o projeto Station Notes", draft?.title)
        assertEquals(ContextTag.PC, draft?.contextTag)
        assertEquals(2, draft?.urgency)
        assertEquals(TaskStatus.OPEN, draft?.status)
        assertEquals(0, draft?.delayMinutes)
    }

    @Test
    fun stripsQwenThinkingTagsAndMarkdownFences() {
        val noisyOutput = """
            <think>preciso classificar como interrupted</think>
            ```json
            {"title":"Retomar relatório da faculdade","context_tag":"pc","urgency":3,"status":"interrupted","delay_minutes":15}
            ```
        """.trimIndent()

        val draft = LlmTriageJsonParser.parseTriageJson(noisyOutput, "tive que parar o relatório")

        assertNotNull(draft)
        assertEquals("Retomar relatório da faculdade", draft?.title)
        assertEquals(TaskStatus.INTERRUPTED, draft?.status)
        assertEquals(3, draft?.urgency)
        assertEquals(15, draft?.delayMinutes)
    }

    @Test
    fun rejectsMalformedOrInvalidFieldValues() {
        assertNull(LlmTriageJsonParser.parseTriageJson("texto solto sem json", "entrada"))
        assertNull(
            LlmTriageJsonParser.parseTriageJson(
                """{"title":"Teste","context_tag":"invalido","urgency":2,"status":"open","delay_minutes":0}""",
                "entrada"
            )
        )
        assertNull(
            LlmTriageJsonParser.parseTriageJson(
                """{"title":"Teste","context_tag":"home","urgency":9,"status":"open","delay_minutes":0}""",
                "entrada"
            )
        )
    }

    @Test
    fun sanitizesNudgeToSingleShortSentenceWithoutEmojis() {
        val raw = "<think>ok</think> \"Em casa agora, aproveite para guardar a chave na mochila! 🚀 Segunda frase que deve ser removida.\""
        val sanitized = LlmTriageJsonParser.sanitizeNudgeOutput(raw)

        assertNotNull(sanitized)
        assertEquals("Em casa agora, aproveite para guardar a chave na mochila!", sanitized)
        val wordCount = sanitized!!.split(Regex("\\s+")).size
        assertTrue(wordCount <= DeterministicNudgeGenerator.MAX_WORDS)
    }

    @Test
    fun sanitizesModelFileNamesSafely() {
        assertEquals("qwen3-4b-q4_k_m.gguf", ModelStorageManager.sanitizeModelFileName("Downloads/qwen3-4b-q4_k_m.gguf"))
        assertEquals("modelo_teste.gguf", ModelStorageManager.sanitizeModelFileName("modelo teste"))
    }
}
