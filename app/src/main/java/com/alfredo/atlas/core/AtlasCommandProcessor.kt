package com.alfredo.atlas.core

import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskStatus
import com.alfredo.atlas.llm.DeterministicTaskParser
import com.alfredo.atlas.llm.ParsedTaskDraft
import com.alfredo.atlas.llm.PortugueseTimeParser
import com.alfredo.atlas.voice.VoiceResponseFormatter
import java.text.Normalizer
import java.time.ZoneId
import java.util.Locale

sealed class AtlasCommandAction {
    data class SpeakOnly(val spokenResponse: String) : AtlasCommandAction()

    data class CreateTask(
        val draft: ParsedTaskDraft,
        val taskToInsert: Task,
        val spokenResponse: String,
        val scheduleAlarmAtMillis: Long?,
        val shouldEnrichWithAi: Boolean
    ) : AtlasCommandAction()

    data class CompleteTask(
        val task: Task,
        val spokenResponse: String
    ) : AtlasCommandAction()

    data class SnoozeTask(
        val task: Task,
        val snoozedUntilMillis: Long,
        val spokenResponse: String
    ) : AtlasCommandAction()

    data class InterruptTask(
        val task: Task,
        val spokenResponse: String
    ) : AtlasCommandAction()
}

class AtlasCommandProcessor(
    private val zoneId: ZoneId = ZoneId.systemDefault()
) {

    private val parser = DeterministicTaskParser(zoneId = zoneId)

    fun process(
        rawInput: String,
        activeTasks: List<Task>,
        nowMillis: Long
    ): AtlasCommandAction {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return AtlasCommandAction.SpeakOnly("Não ouvi nenhuma instrução.")
        }

        val normalized = normalize(trimmed)

        // 1. Consulta à fila ("o que eu tenho pra fazer?", "quais pendências?", "resumo")
        if (isListQuery(normalized)) {
            return AtlasCommandAction.SpeakOnly(buildSummarySpeech(activeTasks))
        }

        // 2. Conclusão / cancelamento de pendência existente ("já fui na academia", "cancela a chave")
        if (isCompletionCommand(normalized)) {
            val matched = findBestMatchingTask(normalized, activeTasks)
            return if (matched != null) {
                val cleanTitle = matched.title.trim().trimEnd('.')
                AtlasCommandAction.CompleteTask(
                    task = matched,
                    spokenResponse = "Feito. Marquei $cleanTitle como concluída."
                )
            } else {
                AtlasCommandAction.SpeakOnly("Não encontrei nenhuma pendência parecida na sua fila.")
            }
        }

        // 3. Adiar pendência existente ("adia a academia 1 hora", "deixa a chave pra depois")
        if (isSnoozeCommand(normalized)) {
            val matched = findBestMatchingTask(normalized, activeTasks)
            if (matched != null) {
                val clock = PortugueseTimeParser.extract(trimmed, nowMillis, zoneId)
                val targetMillis = clock?.targetEpochMillis ?: run {
                    val delayMin = extractDelayMinutes(normalized).takeIf { it > 0 } ?: 30
                    nowMillis + delayMin.toLong() * 60_000L
                }
                val response = if (clock != null) {
                    "Certo. Adiei ${matched.title} para as ${clock.formatted24h}."
                } else {
                    val mins = ((targetMillis - nowMillis) / 60_000L).toInt().coerceAtLeast(1)
                    "Certo. Adiei ${matched.title} por ${VoiceResponseFormatter.formatDelay(mins)}."
                }
                return AtlasCommandAction.SnoozeTask(
                    task = matched,
                    snoozedUntilMillis = targetMillis,
                    spokenResponse = response
                )
            }
        }

        // 4. Interromper pendência já existente ("tive que parar o Station Notes")
        if (isInterruptCommand(normalized)) {
            val matched = findBestMatchingTask(normalized, activeTasks)
            if (matched != null) {
                return AtlasCommandAction.InterruptTask(
                    task = matched,
                    spokenResponse = "Entendido. Vou priorizar a retomada de ${matched.title} na próxima brecha."
                )
            }
        }

        // 5. Captura instantânea de nova pendência (< 5 ms), com enriquecimento Qwen em segundo plano
        val draft = parser.parseSync(trimmed, nowMillis)
        val task = draft.toTask(nowMillis)
        val spoken = VoiceResponseFormatter.formatConfirmation(draft, task)

        return AtlasCommandAction.CreateTask(
            draft = draft,
            taskToInsert = task,
            spokenResponse = spoken,
            scheduleAlarmAtMillis = task.snoozedUntil,
            shouldEnrichWithAi = true
        )
    }

    private fun isListQuery(normalized: String): Boolean {
        val patterns = listOf(
            "o que eu tenho",
            "o que tenho",
            "quais sao minhas pendencias",
            "quais pendencias",
            "minhas pendencias",
            "o que tem pendente",
            "o que esta pendente",
            "o que falta fazer",
            "o que falta",
            "minha lista",
            "me atualiza",
            "quais tarefas",
            "resumo das tarefas",
            "resumo do dia"
        )
        return patterns.any { normalized.contains(it) }
    }

    private fun isCompletionCommand(normalized: String): Boolean {
        val prefixes = listOf(
            "ja fiz ", "ja fui ", "ja mandei ", "ja enviei ", "ja paguei ",
            "ja limpei ", "ja guardei ", "ja resolvi ", "ja chequei ",
            "conclui ", "concluir ", "terminei ", "finalizei ",
            "marca como feito", "marcar como feito", "pode marcar ",
            "tira da lista", "remove ", "remover ", "apaga ", "apagar ",
            "cancela ", "cancelar "
        )
        return prefixes.any { normalized.contains(it) }
    }

    private fun isSnoozeCommand(normalized: String): Boolean {
        val markers = listOf("adia ", "adiar ", "empurra ", "deixa pra depois", "deixar para depois")
        return markers.any { normalized.contains(it) }
    }

    private fun isInterruptCommand(normalized: String): Boolean {
        val markers = listOf("tive que parar", "parei no meio", "interrompi", "pausar ", "pausa ")
        return markers.any { normalized.contains(it) }
    }

    private fun findBestMatchingTask(normalizedQuery: String, activeTasks: List<Task>): Task? {
        if (activeTasks.isEmpty()) return null
        val queryTokens = meaningfulTokens(normalizedQuery)
        if (queryTokens.isEmpty()) {
            return if (activeTasks.size == 1) activeTasks.first() else null
        }

        var bestTask: Task? = null
        var bestScore = 0

        for (task in activeTasks) {
            val taskTokens = meaningfulTokens(normalize("${task.title} ${task.rawInput}"))
            val overlap = queryTokens.count { q ->
                taskTokens.any { t -> t == q || (q.length >= 4 && t.startsWith(q)) || (t.length >= 4 && q.startsWith(t)) }
            }
            if (overlap > bestScore) {
                bestScore = overlap
                bestTask = task
            }
        }
        return if (bestScore > 0) bestTask else null
    }

    private fun buildSummarySpeech(activeTasks: List<Task>): String {
        if (activeTasks.isEmpty()) {
            return "Você não tem nenhuma pendência ativa no momento."
        }
        val count = activeTasks.size
        val top = activeTasks.take(3)
        val interrupted = top.firstOrNull { it.status == TaskStatus.INTERRUPTED }

        return buildString {
            if (count == 1) {
                append("Você tem 1 pendência ativa: ${top.first().title}.")
            } else {
                append("Você tem $count pendências ativas. ")
                if (interrupted != null) {
                    append("Prioridade para retomar: ${interrupted.title}. ")
                    val others = top.filter { it.id != interrupted.id }
                    if (others.isNotEmpty()) {
                        append("Depois: ${others.joinToString(" e ") { it.title }}.")
                    }
                } else {
                    append("Principais: ${top.joinToString(", ") { it.title }}.")
                }
            }
        }
    }

    private fun extractDelayMinutes(normalized: String): Int {
        Regex("(\\d{1,3})\\s*(?:min|minuto|minutos)\\b").find(normalized)?.let {
            return it.groupValues[1].toIntOrNull()?.coerceIn(1, 1440) ?: 0
        }
        Regex("(\\d{1,2})\\s*(?:h|hora|horas)\\b").find(normalized)?.let {
            return ((it.groupValues[1].toIntOrNull() ?: 0) * 60).coerceIn(1, 1440)
        }
        return 0
    }

    private fun meaningfulTokens(normalized: String): Set<String> {
        return normalized
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 && it !in STOP_WORDS }
            .toSet()
    }

    private fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input.lowercase(Locale.forLanguageTag("pt-BR")), Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(decomposed, "").replace(Regex("\\s+"), " ").trim()
    }

    companion object {
        private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
        private val STOP_WORDS = setOf(
            "que", "para", "pra", "com", "uma", "uns", "das", "dos", "nas", "nos",
            "por", "como", "mais", "tarde", "hoje", "agora", "atlas", "lembra",
            "lembre", "lembrar", "tenho", "preciso", "fazer", "feito", "feita",
            "concluida", "concluido", "marcar", "marca", "pode", "tira", "lista",
            "cancela", "cancelar", "remove", "remover", "apaga", "apagar",
            "adia", "adiar", "depois", "tive", "parar", "meio", "pausa", "pausar"
        )
    }
}
