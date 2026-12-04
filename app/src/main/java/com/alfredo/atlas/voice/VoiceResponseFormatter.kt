package com.alfredo.atlas.voice

import android.speech.SpeechRecognizer
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskStatus
import com.alfredo.atlas.llm.ParsedTaskDraft

object VoiceResponseFormatter {

    fun formatConfirmation(draft: ParsedTaskDraft, savedTask: Task): String {
        val cleanTitle = savedTask.title.trim().trimEnd('.', '!', '?')
        val clockLabel = draft.scheduledTimeLabel
        return when {
            savedTask.status == TaskStatus.INTERRUPTED ->
                "Registrado para retomar assim que puder: $cleanTitle."
            !clockLabel.isNullOrBlank() -> {
                val titleWithoutClock = cleanTitle.removeSuffix(" ($clockLabel)").trim()
                "Anotado para as $clockLabel: $titleWithoutClock."
            }
            draft.delayMinutes > 0 ->
                "Anotado para daqui a ${formatDelay(draft.delayMinutes)}: $cleanTitle."
            else ->
                "Anotado: $cleanTitle."
        }
    }

    fun formatDelay(delayMinutes: Int): String {
        val safeMinutes = delayMinutes.coerceAtLeast(1)
        return when {
            safeMinutes % 60 == 0 -> {
                val hours = safeMinutes / 60
                if (hours == 1) "1 hora" else "$hours horas"
            }
            safeMinutes == 1 -> "1 minuto"
            else -> "$safeMinutes minutos"
        }
    }

    fun mapSpeechError(errorCode: Int): String {
        return when (errorCode) {
            SpeechRecognizer.ERROR_AUDIO -> "Erro ao capturar áudio do microfone."
            SpeechRecognizer.ERROR_CLIENT -> "Captura de voz interrompida."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Permissão de microfone necessária para falar com o Atlas."
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Reconhecimento offline indisponível para este idioma no momento."
            SpeechRecognizer.ERROR_NO_MATCH -> "Não entendi o comando. Tente falar novamente."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Reconhecimento de voz ocupado. Tente novamente em instantes."
            SpeechRecognizer.ERROR_SERVER -> "Serviço de reconhecimento de voz indisponível."
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Nenhuma fala detectada."
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Pacote offline pt-BR não instalado no aparelho."
            else -> "Não foi possível concluir a captura de voz (código $errorCode)."
        }
    }
}
