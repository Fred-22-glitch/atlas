package com.alfredo.atlas.llm

import com.alfredo.atlas.data.Task
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId

enum class ParseOrigin {
    LOCAL_QWEN,
    DETERMINISTIC_FALLBACK
}

data class HybridParseResult(
    val draft: ParsedTaskDraft,
    val origin: ParseOrigin
)

class HybridTaskInputParser(
    private val localRunner: LocalPhoneModelRunner?,
    private val fallbackParser: DeterministicTaskParser = DeterministicTaskParser(),
    private val triageTimeoutMs: Long = DEFAULT_TRIAGE_TIMEOUT_MS,
    private val nudgeTimeoutMs: Long = DEFAULT_NUDGE_TIMEOUT_MS,
    private val clockProvider: () -> Long = { System.currentTimeMillis() },
    private val zoneId: ZoneId = ZoneId.systemDefault()
) : TaskInputParser {

    override suspend fun parse(rawInput: String): ParsedTaskDraft =
        parseDetailed(rawInput).draft

    suspend fun parseDetailed(rawInput: String): HybridParseResult {
        val trimmed = rawInput.trim()
        val nowMillis = clockProvider()
        val extractedClock = PortugueseTimeParser.extract(trimmed, nowMillis, zoneId)
        val runner = localRunner

        if (runner != null && runner.isNativeAvailable && runner.hasInstalledModel()) {
            val rawJson = withTimeoutOrNull(triageTimeoutMs) {
                runner.inferTriageJson(trimmed)
            }
            val parsedFromLlm = rawJson?.let { LlmTriageJsonParser.parseTriageJson(it, trimmed) }
            if (parsedFromLlm != null) {
                val rawNudge = withTimeoutOrNull(nudgeTimeoutMs) {
                    runner.inferShortNudge(
                        title = parsedFromLlm.title,
                        contextTag = parsedFromLlm.contextTag.dbValue,
                        status = parsedFromLlm.status.dbValue
                    )
                }
                val refinedNudge = rawNudge?.let { LlmTriageJsonParser.sanitizeNudgeOutput(it) }
                val baseDraft = if (!refinedNudge.isNullOrBlank()) {
                    parsedFromLlm.copy(nudgeText = refinedNudge)
                } else {
                    parsedFromLlm
                }

                // Se o usuário falou horário explícito, aplica o cálculo exato AM/PM ou horário mais próximo.
                // Se NÃO falou horário (ex.: "ir na academia hoje"), deixa a IA + NudgeDecisionEngine decidirem o melhor momento.
                val finalDraft = if (extractedClock != null) {
                    val normalizedTitle = if (baseDraft.title.contains(extractedClock.formatted24h)) {
                        baseDraft.title
                    } else {
                        Task.sanitizeTitle("${baseDraft.title} (${extractedClock.formatted24h})")
                    }
                    baseDraft.copy(
                        title = normalizedTitle,
                        delayMinutes = 0,
                        scheduledAtMillis = extractedClock.targetEpochMillis,
                        scheduledTimeLabel = extractedClock.formatted24h
                    )
                } else {
                    baseDraft
                }

                return HybridParseResult(
                    draft = finalDraft,
                    origin = ParseOrigin.LOCAL_QWEN
                )
            }
        }

        return HybridParseResult(
            draft = fallbackParser.parseSync(trimmed, nowMillis),
            origin = ParseOrigin.DETERMINISTIC_FALLBACK
        )
    }

    companion object {
        // Até 3 minutos no máximo para enriquecimento em segundo plano (sem travar escuta ou UI).
        const val DEFAULT_TRIAGE_TIMEOUT_MS = 120_000L
        const val DEFAULT_NUDGE_TIMEOUT_MS = 60_000L
    }
}
