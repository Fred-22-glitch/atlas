package com.alfredo.atlas.llm

import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskStatus

object LlmTriageJsonParser {

    private val THINK_BLOCK_REGEX = Regex("<think>.*?</think>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val EMOJI_AND_SYMBOL_REGEX = Regex("[\\p{So}\\p{Cs}]")

    fun parseTriageJson(rawOutput: String, originalRawInput: String): ParsedTaskDraft? {
        val cleaned = stripThinkingAndFences(rawOutput)
        val jsonObjectText = extractFirstJsonObject(cleaned) ?: return null
        val fields = parseFlatJsonObject(jsonObjectText) ?: return null

        val rawTitle = (fields["title"] as? String)?.trim().orEmpty()
        if (rawTitle.isEmpty()) return null

        val contextTag = parseStrictContextTag(fields["context_tag"] as? String) ?: return null
        val urgency = (fields["urgency"] as? Int)?.takeIf { it in 1..3 } ?: return null
        val status = parseStrictStatus(fields["status"] as? String) ?: return null
        val delayMinutes = ((fields["delay_minutes"] as? Int) ?: 0).coerceIn(0, 1440)

        val sanitizedTitle = Task.sanitizeTitle(rawTitle)
        val effectiveStatus = if (status == TaskStatus.INTERRUPTED) {
            TaskStatus.INTERRUPTED
        } else if (delayMinutes > 0) {
            TaskStatus.SNOOZED
        } else {
            TaskStatus.OPEN
        }

        return ParsedTaskDraft(
            title = sanitizedTitle,
            rawInput = originalRawInput.trim(),
            contextTag = contextTag,
            urgency = urgency,
            status = status,
            delayMinutes = delayMinutes,
            nudgeText = DeterministicNudgeGenerator.generate(
                title = sanitizedTitle,
                contextTag = contextTag,
                status = effectiveStatus
            )
        )
    }

    fun sanitizeNudgeOutput(rawOutput: String): String? {
        val cleaned = stripThinkingAndFences(rawOutput)
            .replace(EMOJI_AND_SYMBOL_REGEX, "")
            .replace("\r", " ")
            .replace("\n", " ")
            .trim()
            .trim('"', '\'', '`', '«', '»')
            .replace(Regex("\\s+"), " ")

        if (cleaned.isEmpty()) return null

        // Mantém apenas a primeira frase curta caso o modelo tente continuar.
        val firstSentence = cleaned.split(Regex("(?<=[.!?])\\s+")).firstOrNull()?.trim().orEmpty()
        if (firstSentence.isEmpty()) return null

        return DeterministicNudgeGenerator.enforceWordLimit(firstSentence)
    }

    private fun stripThinkingAndFences(text: String): String {
        var result = THINK_BLOCK_REGEX.replace(text, "").trim()
        if (result.startsWith("```")) {
            result = result.removePrefix("```json").removePrefix("```").trim()
            if (result.endsWith("```")) {
                result = result.removeSuffix("```").trim()
            }
        }
        return result
    }

    private fun extractFirstJsonObject(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null

        var depth = 0
        var inString = false
        var escaped = false

        for (i in start until text.length) {
            val ch = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return text.substring(start, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    private fun parseFlatJsonObject(json: String): Map<String, Any>? {
        val map = mutableMapOf<String, Any>()
        var idx = 0

        fun skipWs() {
            while (idx < json.length && json[idx].isWhitespace()) idx++
        }

        fun readString(): String? {
            if (idx >= json.length || json[idx] != '"') return null
            idx++
            val sb = StringBuilder()
            while (idx < json.length) {
                val ch = json[idx++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        if (idx >= json.length) return null
                        when (val esc = json[idx++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (idx + 4 > json.length) return null
                                val hex = json.substring(idx, idx + 4)
                                val code = hex.toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                idx += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            return null
        }

        fun readInt(): Int? {
            val start = idx
            if (idx < json.length && json[idx] == '-') idx++
            while (idx < json.length && json[idx].isDigit()) idx++
            if (idx == start) return null
            return json.substring(start, idx).toIntOrNull()
        }

        skipWs()
        if (idx >= json.length || json[idx] != '{') return null
        idx++
        skipWs()
        if (idx < json.length && json[idx] == '}') return map

        while (idx < json.length) {
            skipWs()
            val key = readString() ?: return null
            skipWs()
            if (idx >= json.length || json[idx] != ':') return null
            idx++
            skipWs()
            if (idx >= json.length) return null

            val value: Any = when {
                json[idx] == '"' -> readString() ?: return null
                json[idx] == '-' || json[idx].isDigit() -> readInt() ?: return null
                else -> return null
            }
            map[key] = value
            skipWs()
            if (idx >= json.length) return null
            when (json[idx]) {
                ',' -> idx++
                '}' -> {
                    idx++
                    return map
                }
                else -> return null
            }
        }
        return null
    }

    private fun parseStrictContextTag(value: String?): ContextTag? {
        val normalized = value?.trim()?.lowercase() ?: return null
        return ContextTag.entries.firstOrNull { it.dbValue == normalized }
    }

    private fun parseStrictStatus(value: String?): TaskStatus? {
        return when (value?.trim()?.lowercase()) {
            "open" -> TaskStatus.OPEN
            "interrupted" -> TaskStatus.INTERRUPTED
            else -> null
        }
    }
}
