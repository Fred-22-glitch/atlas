package com.alfredo.atlas.voice

import android.speech.SpeechRecognizer
import com.alfredo.atlas.llm.DeterministicTaskParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceResponseFormatterTest {

    private val parser = DeterministicTaskParser()
    private val now = 1_700_000_000_000L

    @Test
    fun formatsStandardConfirmationDiscreetly() {
        val draft = parser.parseSync("Lembra de guardar a chave na mochila")
        val task = draft.toTask(now)

        assertEquals(
            "Anotado: Guardar a chave na mochila.",
            VoiceResponseFormatter.formatConfirmation(draft, task)
        )
    }

    @Test
    fun formatsSnoozedConfirmationWithReadableDelay() {
        val draft30 = parser.parseSync("Estou ocupado agora, lembra de pagar a conta daqui 30 minutos")
        val task30 = draft30.toTask(now)
        assertTrue(
            VoiceResponseFormatter.formatConfirmation(draft30, task30)
                .startsWith("Anotado para daqui a 30 minutos:")
        )

        assertEquals("1 minuto", VoiceResponseFormatter.formatDelay(1))
        assertEquals("1 hora", VoiceResponseFormatter.formatDelay(60))
        assertEquals("2 horas", VoiceResponseFormatter.formatDelay(120))
        assertEquals("45 minutos", VoiceResponseFormatter.formatDelay(45))
    }

    @Test
    fun formatsInterruptedConfirmation() {
        val draft = parser.parseSync("Tive que parar no meio da revisão por emergência")
        val task = draft.toTask(now)

        assertTrue(
            VoiceResponseFormatter.formatConfirmation(draft, task)
                .startsWith("Registrado para retomar assim que puder:")
        )
    }

    @Test
    fun mapsSpeechRecognizerErrorsToPortugueseMessages() {
        assertTrue(
            VoiceResponseFormatter.mapSpeechError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
                .contains("microfone", ignoreCase = true)
        )
        assertTrue(
            VoiceResponseFormatter.mapSpeechError(SpeechRecognizer.ERROR_NO_MATCH)
                .contains("Não entendi", ignoreCase = true)
        )
        assertTrue(
            VoiceResponseFormatter.mapSpeechError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
                .contains("pt-BR", ignoreCase = true)
        )
    }
}
