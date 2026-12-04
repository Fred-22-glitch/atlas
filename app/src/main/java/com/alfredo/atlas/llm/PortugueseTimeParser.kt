package com.alfredo.atlas.llm

import java.text.Normalizer
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

enum class DayPeriod {
    MORNING,
    AFTERNOON,
    NIGHT
}

data class ExtractedClockTime(
    val hour24: Int,
    val minute: Int,
    val targetEpochMillis: Long,
    val formatted24h: String,
    val cleanedTextWithoutTime: String
)

object PortugueseTimeParser {

    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")

    private val UNITS = mapOf(
        "zero" to 0,
        "um" to 1, "uma" to 1,
        "dois" to 2, "duas" to 2,
        "tres" to 3,
        "quatro" to 4,
        "cinco" to 5,
        "seis" to 6,
        "sete" to 7,
        "oito" to 8,
        "nove" to 9,
        "dez" to 10,
        "onze" to 11,
        "doze" to 12,
        "treze" to 13,
        "quatorze" to 14, "catorze" to 14,
        "quinze" to 15,
        "dezesseis" to 16,
        "dezessete" to 17,
        "dezoito" to 18,
        "dezenove" to 19
    )

    private val TENS = mapOf(
        "vinte" to 20,
        "trinta" to 30,
        "quarenta" to 40,
        "cinquenta" to 50
    )

    private val HOUR_WORD_PATTERN =
        "(?:vinte\\s+e\\s+(?:um|uma|dois|duas|tres)|vinte|dezenove|dezoito|dezessete|dezesseis|quinze|quatorze|catorze|treze|doze|onze|dez|nove|oito|sete|seis|cinco|quatro|tres|dois|duas|um|uma|zero|\\d{1,2})"

    private val MINUTE_WORD_PATTERN =
        "(?:(?:cinquenta|quarenta|trinta|vinte)(?:\\s+e\\s+(?:um|uma|dois|duas|tres|quatro|cinco|seis|sete|oito|nove))?|dezenove|dezoito|dezessete|dezesseis|quinze|quatorze|catorze|treze|doze|onze|dez|nove|oito|sete|seis|cinco|quatro|tres|dois|duas|um|uma|meia|\\d{1,2})"

    private val PERIOD_PATTERN =
        "(da\\s+manha|de\\s+manha|pela\\s+manha|da\\s+madrugada|de\\s+madrugada|da\\s+tarde|de\\s+tarde|a\\s+tarde|da\\s+noite|de\\s+noite|a\\s+noite)"

    private val SPECIAL_NOON_MIDNIGHT_REGEX = Regex(
        "\\b(?:(?:ao|a|para\\s+o|para\\s+a|ate|perto\\s+do|perto\\s+da)\\s+)?(meio[-\\s]dia|meia[-\\s]noite)(?:\\s+e\\s+($MINUTE_WORD_PATTERN))?\\b"
    )

    // Ex.: "as 3:39 da tarde", "as tres e trinta e nove da tarde", "as 8 da noite", "as 15h30", "para as 7 horas"
    private val PREFIXED_CLOCK_REGEX = Regex(
        "\\b(?:para\\s+as|por\\s+volta\\s+das|perto\\s+das|as)\\s+($HOUR_WORD_PATTERN)(?:\\s*(?:(?::|h)\\s*($MINUTE_WORD_PATTERN)?|\\s+e\\s+($MINUTE_WORD_PATTERN)|\\s+horas?(?:\\s+e\\s+($MINUTE_WORD_PATTERN))?))?(?:\\s*(?:horas?|min|minutos?))?(?:\\s+$PERIOD_PATTERN)?\\b"
    )

    // Ex.: "15:39", "3:39 da tarde", "14h30", "3h39 da tarde" sem preposição "às"
    private val COMPACT_CLOCK_REGEX = Regex(
        "\\b(\\d{1,2})(?::(\\d{2})|h(\\d{1,2})?)(?:\\s+$PERIOD_PATTERN)?\\b"
    )

    fun extract(
        rawInput: String,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): ExtractedClockTime? {
        val normalized = normalize(rawInput)

        // 1. Meio-dia / Meia-noite
        SPECIAL_NOON_MIDNIGHT_REGEX.find(normalized)?.let { match ->
            val kind = match.groupValues[1]
            val minuteRaw = match.groupValues[2].takeIf { it.isNotBlank() }
            val minute = minuteRaw?.let(::parseNumber)?.takeIf { it in 0..59 } ?: 0
            val hour24 = if (kind.startsWith("meio")) 12 else 0
            val target = resolveUnambiguous24h(hour24, minute, nowMillis, zoneId)
            return buildResult(hour24, minute, target, rawInput, match.range, normalized)
        }

        // 2. Expressões com "às / para as / por volta das" (dígitos ou por extenso)
        PREFIXED_CLOCK_REGEX.find(normalized)?.let { match ->
            val hourExpr = match.groupValues[1]
            val minExpr = listOf(
                match.groupValues[2],
                match.groupValues[3],
                match.groupValues[4]
            ).firstOrNull { it.isNotBlank() }
            val periodExpr = match.groupValues[5].takeIf { it.isNotBlank() }

            val rawHour = parseNumber(hourExpr) ?: return null
            if (rawHour !in 0..23) return null
            val minute = if (minExpr != null) {
                parseNumber(minExpr)?.takeIf { it in 0..59 } ?: return null
            } else {
                0
            }

            // Evita falso positivo em "as vezes" ou números sem cara de horário quando não há min/hora/período
            val matchedText = match.value
            val hasExplicitTimeCue = minExpr != null ||
                periodExpr != null ||
                matchedText.contains(":") ||
                Regex("\\b\\d{1,2}h\\b|\\bhoras?\\b").containsMatchIn(matchedText) ||
                matchedText.startsWith("as ") ||
                matchedText.startsWith("para as ")
            if (!hasExplicitTimeCue) return null

            val period = parsePeriod(periodExpr)
            val (resolvedHour24, targetEpoch) = resolveHourAndTarget(
                rawHour = rawHour,
                minute = minute,
                period = period,
                nowMillis = nowMillis,
                zoneId = zoneId
            )
            return buildResult(resolvedHour24, minute, targetEpoch, rawInput, match.range, normalized)
        }

        // 3. Formatos compactos sem preposição ("3:39 da tarde", "15:39", "14h30")
        COMPACT_CLOCK_REGEX.find(normalized)?.let { match ->
            val rawHour = match.groupValues[1].toIntOrNull() ?: return null
            if (rawHour !in 0..23) return null
            val minStr = match.groupValues[2].ifBlank { match.groupValues[3] }
            val minute = if (minStr.isNotBlank()) {
                minStr.toIntOrNull()?.takeIf { it in 0..59 } ?: return null
            } else {
                0
            }
            val period = parsePeriod(match.groupValues[4].takeIf { it.isNotBlank() })
            val (resolvedHour24, targetEpoch) = resolveHourAndTarget(
                rawHour = rawHour,
                minute = minute,
                period = period,
                nowMillis = nowMillis,
                zoneId = zoneId
            )
            return buildResult(resolvedHour24, minute, targetEpoch, rawInput, match.range, normalized)
        }

        return null
    }

    internal fun parseNumber(token: String): Int? {
        val clean = token.trim().replace(Regex("\\s+"), " ")
        if (clean.isEmpty()) return null
        if (clean == "meia") return 30
        clean.toIntOrNull()?.let { return it }
        UNITS[clean]?.let { return it }
        TENS[clean]?.let { return it }

        val parts = clean.split(" e ").map { it.trim() }
        if (parts.size == 2) {
            val ten = TENS[parts[0]] ?: return null
            val unit = UNITS[parts[1]]?.takeIf { it in 1..9 } ?: return null
            return ten + unit
        }
        return null
    }

    private fun parsePeriod(periodExpr: String?): DayPeriod? {
        if (periodExpr.isNullOrBlank()) return null
        return when {
            periodExpr.contains("tarde") -> DayPeriod.AFTERNOON
            periodExpr.contains("noite") -> DayPeriod.NIGHT
            periodExpr.contains("manha") || periodExpr.contains("madrugada") -> DayPeriod.MORNING
            else -> null
        }
    }

    private fun resolveHourAndTarget(
        rawHour: Int,
        minute: Int,
        period: DayPeriod?,
        nowMillis: Long,
        zoneId: ZoneId
    ): Pair<Int, Long> {
        if (period != null) {
            val hour24 = when (period) {
                DayPeriod.AFTERNOON -> if (rawHour in 1..11) rawHour + 12 else rawHour
                DayPeriod.NIGHT -> when {
                    rawHour in 1..11 -> rawHour + 12
                    rawHour == 12 -> 0
                    else -> rawHour
                }
                DayPeriod.MORNING -> if (rawHour == 12) 0 else rawHour
            }
            return hour24 to resolveUnambiguous24h(hour24, minute, nowMillis, zoneId)
        }

        // Sem período explícito: se já estiver em 24h (0 ou 13..23), não há ambiguidade.
        if (rawHour == 0 || rawHour in 13..23) {
            return rawHour to resolveUnambiguous24h(rawHour, minute, nowMillis, zoneId)
        }

        // Sem manhã/tarde/noite (1..12): escolher o horário futuro MAIS PRÓXIMO entre AM e PM.
        val amHour = if (rawHour == 12) 0 else rawHour
        val pmHour = if (rawHour == 12) 12 else rawHour + 12

        val amTarget = resolveUnambiguous24h(amHour, minute, nowMillis, zoneId)
        val pmTarget = resolveUnambiguous24h(pmHour, minute, nowMillis, zoneId)

        return if ((pmTarget - nowMillis) < (amTarget - nowMillis)) {
            pmHour to pmTarget
        } else {
            amHour to amTarget
        }
    }

    private fun resolveUnambiguous24h(
        hour24: Int,
        minute: Int,
        nowMillis: Long,
        zoneId: ZoneId
    ): Long {
        val nowZoned = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
        var candidate = nowZoned.with(LocalTime.of(hour24, minute, 0, 0))
        if (!candidate.toInstant().toEpochMilli().let { it > nowMillis }) {
            candidate = candidate.plusDays(1)
        }
        return candidate.toInstant().toEpochMilli()
    }

    private fun buildResult(
        hour24: Int,
        minute: Int,
        targetEpochMillis: Long,
        rawInput: String,
        normalizedRange: IntRange,
        normalizedFull: String
    ): ExtractedClockTime {
        val formatted24h = String.format(Locale.US, "%02d:%02d", hour24, minute)
        val cleaned = removeNormalizedSpan(rawInput, normalizedFull, normalizedRange)
        return ExtractedClockTime(
            hour24 = hour24,
            minute = minute,
            targetEpochMillis = targetEpochMillis,
            formatted24h = formatted24h,
            cleanedTextWithoutTime = cleaned
        )
    }

    private fun removeNormalizedSpan(
        rawInput: String,
        normalizedFull: String,
        normalizedRange: IntRange
    ): String {
        // Mapeia palavras correspondentes mantendo pontuação/acentos originais fora do trecho de horário.
        val beforeWords = normalizedFull.substring(0, normalizedRange.first).trim()
            .split(Regex("\\s+")).filter { it.isNotEmpty() }.size
        val spanWords = normalizedFull.substring(normalizedRange.first, normalizedRange.last + 1).trim()
            .split(Regex("\\s+")).filter { it.isNotEmpty() }.size

        val rawWords = rawInput.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (beforeWords + spanWords <= rawWords.size) {
            val kept = rawWords.take(beforeWords) + rawWords.drop(beforeWords + spanWords)
            return kept.joinToString(" ")
                .replace(Regex("\\s+([,.;!?])"), "$1")
                .trim(' ', ',', '-', ':')
        }
        return rawInput.trim()
    }

    private fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input.lowercase(Locale.forLanguageTag("pt-BR")), Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(decomposed, "").replace(Regex("\\s+"), " ").trim()
    }
}
