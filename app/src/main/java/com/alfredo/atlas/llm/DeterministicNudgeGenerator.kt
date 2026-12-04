package com.alfredo.atlas.llm

import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.TaskStatus

object DeterministicNudgeGenerator {
    const val MAX_WORDS = 18

    fun generate(
        title: String,
        contextTag: ContextTag,
        status: TaskStatus
    ): String {
        val cleanTitle = title.trim().trimEnd('.', '!', '?')
        val candidate = when {
            status == TaskStatus.INTERRUPTED -> "Quando puder, retome: $cleanTitle."
            contextTag == ContextTag.PC -> "No PC agora, vale resolver: $cleanTitle."
            contextTag == ContextTag.HOME -> "Em casa, lembre de $cleanTitle."
            contextTag == ContextTag.OUTSIDE -> "Enquanto estiver fora, resolva: $cleanTitle."
            contextTag == ContextTag.QUICK -> "Se tiver um minuto livre: $cleanTitle."
            else -> "Lembrete pendente: $cleanTitle."
        }
        return enforceWordLimit(candidate)
    }

    fun enforceWordLimit(text: String, maxWords: Int = MAX_WORDS): String {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size <= maxWords) {
            return words.joinToString(" ")
        }
        val trimmed = words.take(maxWords).joinToString(" ").trimEnd(',', ';', ':')
        return if (trimmed.endsWith(".")) trimmed else "$trimmed."
    }
}
