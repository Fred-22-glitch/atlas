package com.alfredo.atlas.llm

import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskStatus
import java.text.Normalizer
import java.time.ZoneId
import java.util.Locale

class DeterministicTaskParser(
    private val clockProvider: () -> Long = { System.currentTimeMillis() },
    private val zoneId: ZoneId = ZoneId.systemDefault()
) : TaskInputParser {

    override suspend fun parse(rawInput: String): ParsedTaskDraft =
        parseSync(rawInput, clockProvider())

    fun parseSync(
        rawInput: String,
        nowMillis: Long = clockProvider()
    ): ParsedTaskDraft {
        val trimmed = rawInput.trim()
        val normalized = normalizeForMatch(trimmed)

        val status = detectStatus(normalized)
        val contextTag = detectContextTag(normalized)
        val urgency = detectUrgency(normalized, status)
        val extractedClock = PortugueseTimeParser.extract(trimmed, nowMillis, zoneId)
        val delayMinutes = if (extractedClock != null) 0 else detectDelayMinutes(normalized)

        val baseTitleText = extractedClock?.cleanedTextWithoutTime?.takeIf { it.isNotBlank() } ?: trimmed
        val cleanTitle = extractTitle(baseTitleText)
        val finalTitle = if (extractedClock != null) {
            Task.sanitizeTitle("$cleanTitle (${extractedClock.formatted24h})")
        } else {
            cleanTitle
        }

        val effectiveStatus = when {
            status == TaskStatus.INTERRUPTED -> TaskStatus.INTERRUPTED
            extractedClock != null || delayMinutes > 0 -> TaskStatus.SNOOZED
            else -> TaskStatus.OPEN
        }
        val nudgeText = DeterministicNudgeGenerator.generate(
            title = cleanTitle,
            contextTag = contextTag,
            status = effectiveStatus
        )

        return ParsedTaskDraft(
            title = finalTitle,
            rawInput = trimmed,
            contextTag = contextTag,
            urgency = urgency,
            status = status,
            delayMinutes = delayMinutes,
            scheduledAtMillis = extractedClock?.targetEpochMillis,
            scheduledTimeLabel = extractedClock?.formatted24h,
            nudgeText = nudgeText
        )
    }

    private fun detectStatus(normalized: String): TaskStatus {
        val interruptedMarkers = listOf(
            "interromp",
            "parei no meio",
            "tive que parar",
            "preciso parar",
            "retomar",
            "larguei no meio",
            "pausar essa",
            "emergencia"
        )
        return if (interruptedMarkers.any { normalized.contains(it) }) {
            TaskStatus.INTERRUPTED
        } else {
            TaskStatus.OPEN
        }
    }

    private fun detectContextTag(normalized: String): ContextTag {
        val pcKeywords = listOf(
            " pc", "pc ", "computador", "servidor", "notebook", "projeto",
            "station notes", "git", "github", "codigo", "compilar", "backup",
            "planilha", "terminal", "ide", "android studio"
        )
        if (matchesAny(normalized, pcKeywords)) return ContextTag.PC

        val quickKeywords = listOf(
            "mensagem", "e-mail", "email", "checar", "responder", "ligar",
            "whatsapp", "zap", "avisar", "confirmar", "agendar", "pix",
            "orientadora", "orientador", "telefonar", "mandar msg"
        )
        if (matchesAny(normalized, quickKeywords)) return ContextTag.QUICK

        val homeKeywords = listOf(
            "casa", "chave", "mochila", "antes de sair", "sair de casa",
            "porta", "lixo", "roupa", "quarto", "cozinha", "carregador",
            "guardar", "limpar", "lavar", "geladeira"
        )
        if (matchesAny(normalized, homeKeywords)) return ContextTag.HOME

        val outsideKeywords = listOf(
            "na rua", "academia", "treino", "treinar", "medico", "dentista",
            "mercado", "supermercado", "farmacia", "padaria",
            "banco", "correios", "comprar", "posto", "passar no", "passar na",
            "ir no", "ir na"
        )
        if (matchesAny(normalized, outsideKeywords)) return ContextTag.OUTSIDE

        return ContextTag.ANY
    }

    private fun detectUrgency(normalized: String, status: TaskStatus): Int {
        if (status == TaskStatus.INTERRUPTED) return 3

        val criticalKeywords = listOf(
            "urgente", "critico", "emergencia", "hoje sem falta",
            "imediato", "prazo hoje", "nao posso esquecer"
        )
        if (matchesAny(normalized, criticalKeywords)) return 3

        val importantKeywords = listOf(
            "importante", "hoje", "academia", "orientadora", "orientador", "faculdade",
            "trabalho", "conta", "pagar", "chave", "mochila",
            "servidor", "projeto", "entregar"
        )
        if (matchesAny(normalized, importantKeywords)) return 2

        return 1
    }

    private fun detectDelayMinutes(normalized: String): Int {
        val minutesMatch = Regex("(?:daqui a?|em)\\s+(\\d{1,3})\\s*(?:min|minuto|minutos)\\b")
            .find(normalized)
        if (minutesMatch != null) {
            return minutesMatch.groupValues[1].toIntOrNull()?.coerceIn(1, 1440) ?: 0
        }

        val hoursMatch = Regex("(?:daqui a?|em)\\s+(\\d{1,2})\\s*(?:h|hora|horas)\\b")
            .find(normalized)
        if (hoursMatch != null) {
            val hours = hoursMatch.groupValues[1].toIntOrNull() ?: 0
            return (hours * 60).coerceIn(1, 1440)
        }

        val busyMarkers = listOf("estou ocupado", "to ocupado", "agora nao da", "ocupado agora")
        if (busyMarkers.any { normalized.contains(it) }) {
            return 30
        }

        if (normalized.contains("mais tarde") || normalized.contains("depois")) {
            return 45
        }

        return 0
    }

    private fun extractTitle(rawInput: String): String {
        var cleaned = rawInput.trim().replace(Regex("\\s+"), " ")
        for (pattern in LEADING_FILLER_PATTERNS) {
            cleaned = cleaned.replaceFirst(pattern, "").trim()
        }
        cleaned = cleaned.trimStart(',', ':', '-', ' ').trimEnd('.', '!', '?')
        if (cleaned.isEmpty()) {
            cleaned = rawInput.trim()
        }
        val capitalized = cleaned.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.forLanguageTag("pt-BR")) else ch.toString()
        }
        return Task.sanitizeTitle(capitalized)
    }

    private fun matchesAny(normalized: String, keywords: List<String>): Boolean {
        val padded = " $normalized "
        return keywords.any { keyword ->
            if (keyword.startsWith(" ") || keyword.endsWith(" ")) {
                padded.contains(keyword)
            } else {
                normalized.contains(keyword)
            }
        }
    }

    private fun normalizeForMatch(input: String): String {
        val decomposed = Normalizer.normalize(input.lowercase(Locale.forLanguageTag("pt-BR")), Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(decomposed, "").replace(Regex("\\s+"), " ").trim()
    }

    companion object {
        private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")

        private val LEADING_FILLER_PATTERNS = listOf(
            Regex("^(?:ei\\s+)?atlas[,:\\s]+", RegexOption.IGNORE_CASE),
            Regex("^(?:por favor[,:\\s]+)", RegexOption.IGNORE_CASE),
            Regex("^(?:me\\s+)?lembr(?:a|ar|e)(?:\\s+de)?\\s+", RegexOption.IGNORE_CASE),
            Regex("^(?:n[aã]o\\s+(?:me\\s+)?deixa\\s+esquecer\\s+de|n[aã]o\\s+esquece(?:r)?\\s+de)\\s+", RegexOption.IGNORE_CASE),
            Regex("^(?:eu\\s+)?(?:tenho\\s+que|preciso(?:\\s+de)?)\\s+", RegexOption.IGNORE_CASE),
            Regex("^(?:anota(?:\\s+a[ií])?\\s*(?:que\\s+)?)", RegexOption.IGNORE_CASE)
        )
    }
}
