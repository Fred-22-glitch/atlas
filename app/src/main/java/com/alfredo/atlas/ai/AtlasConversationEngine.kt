package com.alfredo.atlas.ai

import com.alfredo.atlas.core.AtlasCommandAction
import com.alfredo.atlas.core.AtlasCommandProcessor
import com.alfredo.atlas.data.ChatMessage
import com.alfredo.atlas.data.ChatRepository
import com.alfredo.atlas.data.ChatRole
import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskRepository
import com.alfredo.atlas.data.TaskStatus
import com.alfredo.atlas.diagnostics.AtlasLogger
import com.alfredo.atlas.diagnostics.LogCategory
import com.alfredo.atlas.llm.DeterministicNudgeGenerator
import com.alfredo.atlas.llm.LocalPhoneModelRunner
import com.alfredo.atlas.llm.PortugueseTimeParser
import kotlinx.coroutines.withTimeoutOrNull
import java.text.Normalizer
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

data class ScheduledAlarmChange(
    val taskId: Long,
    val triggerAtMillis: Long? // null = cancelar alarme
)

data class AssistantTurnResult(
    val spokenReply: String,
    val brainSource: String,
    val actionSummary: String?,
    val focusedTaskId: Long?,
    val expectFollowUp: Boolean,
    val quickReplies: List<String>,
    val alarmChanges: List<ScheduledAlarmChange>
)

class AtlasConversationEngine(
    private val taskRepository: TaskRepository,
    private val chatRepository: ChatRepository,
    private val localRunner: LocalPhoneModelRunner?,
    private val remoteClient: RemoteAiClient?,
    private val zoneId: ZoneId = ZoneId.systemDefault()
) {

    private val commandProcessor = AtlasCommandProcessor(zoneId = zoneId)
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    suspend fun handleTurn(
        userInput: String,
        nowMillis: Long,
        isHomeWifi: Boolean
    ): AssistantTurnResult {
        val trimmed = userInput.trim()
        val start = System.currentTimeMillis()
        AtlasLogger.info(LogCategory.AI, "Entrada do usuário: \"$trimmed\"")

        val recentHistory = chatRepository.getRecentChronological(limit = 10)
        val previousFocusedId = chatRepository.getLastFocusedTaskId()
        val activeTasks = taskRepository.getActiveTasks()

        // Persiste a mensagem do usuário imediatamente no histórico.
        chatRepository.insert(
            ChatMessage(
                role = ChatRole.USER,
                content = trimmed,
                relatedTaskId = previousFocusedId,
                timestamp = nowMillis
            )
        )

        // 1. Tenta cérebro LLM (Remoto/LAN opcional -> Qwen local .gguf se instalado)
        val llmResult = tryLlmBrain(
            userInput = trimmed,
            nowMillis = nowMillis,
            isHomeWifi = isHomeWifi,
            activeTasks = activeTasks,
            focusedTaskId = previousFocusedId,
            recentHistory = recentHistory
        )

        val turnResult = llmResult ?: handleContextualSmartTurn(
            userInput = trimmed,
            nowMillis = nowMillis,
            isHomeWifi = isHomeWifi,
            activeTasks = activeTasks,
            focusedTaskId = previousFocusedId
        )

        chatRepository.insert(
            ChatMessage(
                role = ChatRole.ASSISTANT,
                content = turnResult.spokenReply,
                actionSummary = turnResult.actionSummary,
                relatedTaskId = turnResult.focusedTaskId,
                timestamp = System.currentTimeMillis()
            )
        )

        AtlasLogger.info(
            LogCategory.AI,
            "Turno concluído via [${turnResult.brainSource}] (followUp=${turnResult.expectFollowUp}): \"${turnResult.spokenReply}\"",
            System.currentTimeMillis() - start
        )
        return turnResult
    }

    private suspend fun tryLlmBrain(
        userInput: String,
        nowMillis: Long,
        isHomeWifi: Boolean,
        activeTasks: List<Task>,
        focusedTaskId: Long?,
        recentHistory: List<ChatMessage>
    ): AssistantTurnResult? {
        val systemPrompt = AtlasAssistantProtocol.buildSystemPrompt(
            nowMillis = nowMillis,
            isHomeWifi = isHomeWifi,
            activeTasks = activeTasks,
            focusedTaskId = focusedTaskId,
            zoneId = zoneId
        )
        val userPrompt = AtlasAssistantProtocol.buildUserConversationPrompt(recentHistory, userInput)

        // 1A. Remoto / LAN opcional (se configurado)
        val remotePair = remoteClient?.completeIfConfigured(systemPrompt, userPrompt)
        if (remotePair != null) {
            val parsed = AtlasAssistantProtocol.parseModelTurn(remotePair.first)
            if (parsed != null) {
                return applyProtocolTurn(parsed, remotePair.second, userInput, nowMillis, activeTasks, focusedTaskId)
            }
        }

        // 1B. Qwen embarcado no POCO F7 (se .gguf estiver instalado)
        val runner = localRunner
        if (runner != null && runner.isNativeAvailable && runner.hasInstalledModel()) {
            val startLlm = System.currentTimeMillis()
            val rawOut = withTimeoutOrNull(150_000L) {
                runner.inferAssistantReply(
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    maxTokens = 320,
                    temperature = 0.35f
                )
            }
            if (!rawOut.isNullOrBlank()) {
                val elapsed = (System.currentTimeMillis() - startLlm).coerceAtLeast(1L)
                val approxTokens = (rawOut.length / 4).coerceAtLeast(1)
                val tokPerSec = String.format(Locale.US, "%.1f", approxTokens * 1000.0 / elapsed)
                AtlasLogger.info(
                    LogCategory.AI,
                    "Qwen local gerou ~${approxTokens} tokens (~$tokPerSec tok/s)",
                    elapsed
                )
                val parsed = AtlasAssistantProtocol.parseModelTurn(rawOut)
                if (parsed != null) {
                    val modelLabel = runner.loadedModelName ?: "Qwen Local"
                    return applyProtocolTurn(parsed, modelLabel, userInput, nowMillis, activeTasks, focusedTaskId)
                }
            }
        }

        return null
    }

    private fun applyProtocolTurn(
        parsed: ParsedAssistantTurn,
        brainSource: String,
        rawUserInput: String,
        nowMillis: Long,
        activeTasks: List<Task>,
        previousFocusedId: Long?
    ): AssistantTurnResult {
        val alarms = mutableListOf<ScheduledAlarmChange>()
        val summaries = mutableListOf<String>()
        var currentFocusId = previousFocusedId

        // Se o usuário falou um horário explícito em PT-BR (ex.: "às três e trinta e nove da tarde"),
        // calculamos o timestamp exato para garantir 100% de precisão matemática.
        val explicitUserClock = PortugueseTimeParser.extract(rawUserInput, nowMillis, zoneId)

        for (act in parsed.actions) {
            when (act.op) {
                "create" -> {
                    val baseTitle = act.title?.takeIf { it.isNotBlank() } ?: continue
                    val resolvedTarget = explicitUserClock?.targetEpochMillis
                        ?: resolveTime24h(act.time24h, nowMillis)
                        ?: act.delayMinutes?.takeIf { it > 0 }?.let { nowMillis + it * 60_000L }

                    val tag = act.contextTag ?: ContextTag.ANY
                    val urg = act.urgency ?: 2
                    val status = if (resolvedTarget != null) TaskStatus.SNOOZED else TaskStatus.OPEN
                    val finalTitle = formatTitleWithOptionalClock(baseTitle, resolvedTarget)

                    val id = taskRepository.insert(
                        Task(
                            title = finalTitle,
                            rawInput = rawUserInput,
                            contextTag = tag,
                            urgency = urg,
                            status = status,
                            nudgeText = DeterministicNudgeGenerator.generate(baseTitle, tag, status),
                            createdAt = nowMillis,
                            snoozedUntil = resolvedTarget
                        )
                    )
                    currentFocusId = id
                    if (resolvedTarget != null) {
                        alarms += ScheduledAlarmChange(id, resolvedTarget)
                        summaries += "Criada: $finalTitle"
                    } else {
                        summaries += "Na fila (${tag.dbValue}): $finalTitle"
                    }
                }

                "reschedule" -> {
                    val targetId = act.taskId ?: previousFocusedId ?: activeTasks.firstOrNull()?.id ?: continue
                    val existing = taskRepository.getById(targetId) ?: continue
                    val clearTime = act.time24h.equals("clear", ignoreCase = true)
                    val newEpoch = if (clearTime) {
                        null
                    } else {
                        explicitUserClock?.targetEpochMillis
                            ?: resolveTime24h(act.time24h, nowMillis)
                            ?: act.delayMinutes?.takeIf { it > 0 }?.let { nowMillis + it * 60_000L }
                    }
                    val newStatus = if (newEpoch != null) TaskStatus.SNOOZED else TaskStatus.OPEN
                    val strippedTitle = stripClockSuffix(act.title ?: existing.title)
                    val updatedTitle = formatTitleWithOptionalClock(strippedTitle, newEpoch)
                    val newTag = act.contextTag ?: existing.contextTag

                    taskRepository.updateScheduleAndContext(
                        taskId = targetId,
                        title = updatedTitle,
                        contextTag = newTag,
                        urgency = act.urgency ?: existing.urgency,
                        status = newStatus,
                        snoozedUntil = newEpoch,
                        nudgeText = DeterministicNudgeGenerator.generate(strippedTitle, newTag, newStatus)
                    )
                    currentFocusId = targetId
                    alarms += ScheduledAlarmChange(targetId, newEpoch)
                    summaries += "Ajustada: $updatedTitle"
                }

                "complete" -> {
                    val targetId = act.taskId ?: previousFocusedId ?: continue
                    val existing = taskRepository.getById(targetId) ?: continue
                    taskRepository.updateStatus(targetId, TaskStatus.DONE, null)
                    alarms += ScheduledAlarmChange(targetId, null)
                    summaries += "Concluída: ${existing.title}"
                    if (currentFocusId == targetId) currentFocusId = null
                }

                "interrupt" -> {
                    val targetId = act.taskId ?: previousFocusedId ?: continue
                    val existing = taskRepository.getById(targetId) ?: continue
                    taskRepository.updateStatus(targetId, TaskStatus.INTERRUPTED, null)
                    alarms += ScheduledAlarmChange(targetId, null)
                    currentFocusId = targetId
                    summaries += "Interrompida: ${existing.title}"
                }

                "delete" -> {
                    val targetId = act.taskId ?: previousFocusedId ?: continue
                    val existing = taskRepository.getById(targetId) ?: continue
                    taskRepository.delete(targetId)
                    alarms += ScheduledAlarmChange(targetId, null)
                    summaries += "Removida: ${existing.title}"
                    if (currentFocusId == targetId) currentFocusId = null
                }
            }
        }

        val quick = buildSmartQuickReplies(parsed.expectFollowUp, currentFocusId != null)
        return AssistantTurnResult(
            spokenReply = parsed.spokenReply,
            brainSource = brainSource,
            actionSummary = summaries.takeIf { it.isNotEmpty() }?.joinToString(" • "),
            focusedTaskId = currentFocusId,
            expectFollowUp = parsed.expectFollowUp,
            quickReplies = quick,
            alarmChanges = alarms
        )
    }

    /**
     * Motor de diálogo multi-turno local instantâneo (< 10 ms) quando nenhum modelo GGUF/API está ativo.
     * Mantém conversa real: entende saudações, agradecimentos, ajustes de horário na tarefa em foco,
     * mudanças para contexto "em casa" / "janela livre" e faz perguntas proativas de agendamento!
     */
    private fun handleContextualSmartTurn(
        userInput: String,
        nowMillis: Long,
        isHomeWifi: Boolean,
        activeTasks: List<Task>,
        focusedTaskId: Long?
    ): AssistantTurnResult {
        val norm = normalize(userInput)
        val focusedTask = focusedTaskId?.let { id -> activeTasks.firstOrNull { it.id == id } }

        // A. Fechamento educado / confirmação curta ("valeu", "obrigado", "só isso", "perfeito", "deixa assim")
        if (isClosingOrThanks(norm)) {
            return AssistantTurnResult(
                spokenReply = "Combinado! Qualquer ajuste é só me chamar.",
                brainSource = "Diálogo Contextual",
                actionSummary = null,
                focusedTaskId = focusedTaskId,
                expectFollowUp = false,
                quickReplies = listOf("Como está meu dia?", "Tenho uma pendência nova"),
                alarmChanges = emptyList()
            )
        }

        // B. Saudação / conversa rápida ("bom dia", "boa tarde", "oi atlas", "tudo bem?")
        if (isGreeting(norm)) {
            val pendingCount = activeTasks.size
            val statusPart = if (pendingCount == 0) {
                "Sua agenda está livre agora. Quer planejar algo para hoje?"
            } else {
                "Você tem $pendingCount ${if (pendingCount == 1) "pendência ativa" else "pendências ativas"}. Quer revisar os horários ou anotar algo novo?"
            }
            return AssistantTurnResult(
                spokenReply = "Fala, Alfredo! $statusPart",
                brainSource = "Diálogo Contextual",
                actionSummary = null,
                focusedTaskId = focusedTaskId,
                expectFollowUp = true,
                quickReplies = if (pendingCount > 0) {
                    listOf("Me atualiza da lista", "Quero anotar algo")
                } else {
                    listOf("Lembra de ir na academia hoje", "Revisar projeto no PC")
                },
                alarmChanges = emptyList()
            )
        }

        // C. Resposta contextual ajustando a tarefa em foco (ex.: "coloca às 19h30", "muda pra 20h", "deixa livre", "quando chegar em casa")
        if (focusedTask != null && isFollowUpAdjustment(norm, userInput, nowMillis)) {
            return applyFocusedAdjustment(focusedTask, norm, userInput, nowMillis, activeTasks)
        }

        // D. Comandos diretos (listar, concluir, adiar, interromper ou criar nova pendência)
        return when (val cmd = commandProcessor.process(userInput, activeTasks, nowMillis)) {
            is AtlasCommandAction.SpeakOnly -> AssistantTurnResult(
                spokenReply = cmd.spokenResponse,
                brainSource = "Diálogo Contextual",
                actionSummary = null,
                focusedTaskId = focusedTaskId,
                expectFollowUp = false,
                quickReplies = listOf("Quero anotar algo", "Limpar concluídas"),
                alarmChanges = emptyList()
            )

            is AtlasCommandAction.CompleteTask -> {
                taskRepository.updateStatus(cmd.task.id, TaskStatus.DONE, null)
                AssistantTurnResult(
                    spokenReply = cmd.spokenResponse,
                    brainSource = "Diálogo Contextual",
                    actionSummary = "Concluída: ${cmd.task.title}",
                    focusedTaskId = null,
                    expectFollowUp = false,
                    quickReplies = listOf("O que falta fazer?"),
                    alarmChanges = listOf(ScheduledAlarmChange(cmd.task.id, null))
                )
            }

            is AtlasCommandAction.SnoozeTask -> {
                val stripped = stripClockSuffix(cmd.task.title)
                val newTitle = formatTitleWithOptionalClock(stripped, cmd.snoozedUntilMillis)
                taskRepository.updateScheduleAndContext(
                    taskId = cmd.task.id,
                    title = newTitle,
                    status = TaskStatus.SNOOZED,
                    snoozedUntil = cmd.snoozedUntilMillis
                )
                AssistantTurnResult(
                    spokenReply = cmd.spokenResponse,
                    brainSource = "Diálogo Contextual",
                    actionSummary = "Reagendada: $newTitle",
                    focusedTaskId = cmd.task.id,
                    expectFollowUp = false,
                    quickReplies = listOf("Muda para +1 hora", "Deixa sem horário fixo"),
                    alarmChanges = listOf(ScheduledAlarmChange(cmd.task.id, cmd.snoozedUntilMillis))
                )
            }

            is AtlasCommandAction.InterruptTask -> {
                taskRepository.updateStatus(cmd.task.id, TaskStatus.INTERRUPTED, null)
                AssistantTurnResult(
                    spokenReply = cmd.spokenResponse,
                    brainSource = "Diálogo Contextual",
                    actionSummary = "Pausada (prioridade): ${cmd.task.title}",
                    focusedTaskId = cmd.task.id,
                    expectFollowUp = false,
                    quickReplies = listOf("Me lembre daqui 30 minutos", "O que tenho pra fazer?"),
                    alarmChanges = listOf(ScheduledAlarmChange(cmd.task.id, null))
                )
            }

            is AtlasCommandAction.CreateTask -> {
                val newId = taskRepository.insert(cmd.taskToInsert)
                val alarms = cmd.scheduleAlarmAtMillis?.let {
                    listOf(ScheduledAlarmChange(newId, it))
                }.orEmpty()

                // Comportamento proativo de ASSISTENTE REAL:
                // 1) Se marcou horário e há conflito próximo (< 25 min de outra tarefa), avisa e pergunta!
                val conflict = cmd.scheduleAlarmAtMillis?.let { target ->
                    findConflictingTask(target, activeTasks)
                }

                if (conflict != null && cmd.scheduleAlarmAtMillis != null) {
                    val conflictTime = Instant.ofEpochMilli(conflict.snoozedUntil ?: nowMillis)
                        .atZone(zoneId).format(timeFormatter)
                    val suggestedShift = Instant.ofEpochMilli(cmd.scheduleAlarmAtMillis + 3_600_000L)
                        .atZone(zoneId).format(timeFormatter)
                    val reply = "${cmd.spokenResponse} Porém você já tem ${stripClockSuffix(conflict.title)} às $conflictTime. Quer jogar essa para as $suggestedShift?"
                    return AssistantTurnResult(
                        spokenReply = reply,
                        brainSource = "Diálogo Contextual",
                        actionSummary = "Criada: ${cmd.taskToInsert.title}",
                        focusedTaskId = newId,
                        expectFollowUp = true,
                        quickReplies = listOf("Muda para $suggestedShift", "Pode manter assim"),
                        alarmChanges = alarms
                    )
                }

                // 2) Se NÃO tem horário marcado, sugere proativamente um horário ou contexto conforme a situação!
                if (cmd.scheduleAlarmAtMillis == null && cmd.taskToInsert.status == TaskStatus.OPEN) {
                    val suggestion = suggestSmartTimeForNewTask(cmd.taskToInsert, nowMillis, isHomeWifi)
                    return AssistantTurnResult(
                        spokenReply = suggestion.first,
                        brainSource = "Diálogo Contextual",
                        actionSummary = "Na fila (${cmd.taskToInsert.contextTag.dbValue}): ${cmd.taskToInsert.title}",
                        focusedTaskId = newId,
                        expectFollowUp = true,
                        quickReplies = suggestion.second,
                        alarmChanges = emptyList()
                    )
                }

                AssistantTurnResult(
                    spokenReply = cmd.spokenResponse,
                    brainSource = "Diálogo Contextual",
                    actionSummary = "Agendada: ${cmd.taskToInsert.title}",
                    focusedTaskId = newId,
                    expectFollowUp = false,
                    quickReplies = listOf("Muda para 30 min depois", "Deixa sem hora fixa"),
                    alarmChanges = alarms
                )
            }
        }
    }

    private fun applyFocusedAdjustment(
        focusedTask: Task,
        norm: String,
        rawInput: String,
        nowMillis: Long,
        activeTasks: List<Task>
    ): AssistantTurnResult {
        val baseTitle = stripClockSuffix(focusedTask.title)

        // Mudar para "quando chegar em casa"
        if (norm.contains("chegar em casa") || norm.contains("em casa") || norm.contains("wifi de casa")) {
            taskRepository.updateScheduleAndContext(
                taskId = focusedTask.id,
                title = baseTitle,
                contextTag = ContextTag.HOME,
                status = TaskStatus.OPEN,
                snoozedUntil = null,
                nudgeText = DeterministicNudgeGenerator.generate(baseTitle, ContextTag.HOME, TaskStatus.OPEN)
            )
            return AssistantTurnResult(
                spokenReply = "Fechado! Deixei $baseTitle sem hora fixa para te lembrar assim que conectar no Wi-Fi de casa.",
                brainSource = "Diálogo Contextual",
                actionSummary = "Ajustada para Casa: $baseTitle",
                focusedTaskId = focusedTask.id,
                expectFollowUp = false,
                quickReplies = listOf("Como está meu dia?"),
                alarmChanges = listOf(ScheduledAlarmChange(focusedTask.id, null))
            )
        }

        // Deixar sem hora fixa / janela livre ("deixa livre", "sem horario", "quando der", "pode manter na janela")
        if (norm.contains("deixa livre") || norm.contains("janela livre") ||
            norm.contains("sem horario") || norm.contains("sem hora") || norm.contains("quando der")
        ) {
            taskRepository.updateScheduleAndContext(
                taskId = focusedTask.id,
                title = baseTitle,
                status = TaskStatus.OPEN,
                snoozedUntil = null,
                nudgeText = DeterministicNudgeGenerator.generate(baseTitle, focusedTask.contextTag, TaskStatus.OPEN)
            )
            return AssistantTurnResult(
                spokenReply = "Perfeito, mantive $baseTitle na janela inteligente. Eu escolho uma boa brecha para te cutucar.",
                brainSource = "Diálogo Contextual",
                actionSummary = "Janela inteligente: $baseTitle",
                focusedTaskId = focusedTask.id,
                expectFollowUp = false,
                quickReplies = listOf("O que falta fazer?"),
                alarmChanges = listOf(ScheduledAlarmChange(focusedTask.id, null))
            )
        }

        // Extrair novo horário explícito ou relativo ("às 19h30", "18:00", "daqui 40 minutos")
        val clock = PortugueseTimeParser.extract(rawInput, nowMillis, zoneId)
        val relativeMin = Regex("(\\d{1,3})\\s*(?:min|minuto|minutos)\\b").find(norm)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("(\\d{1,2})\\s*(?:h|hora|horas)\\b").find(norm)?.groupValues?.get(1)?.toIntOrNull()?.times(60)

        val newTarget = clock?.targetEpochMillis
            ?: relativeMin?.takeIf { it > 0 }?.let { nowMillis + it * 60_000L }

        if (newTarget != null) {
            val formatted = Instant.ofEpochMilli(newTarget).atZone(zoneId).format(timeFormatter)
            val updatedTitle = formatTitleWithOptionalClock(baseTitle, newTarget)
            taskRepository.updateScheduleAndContext(
                taskId = focusedTask.id,
                title = updatedTitle,
                status = TaskStatus.SNOOZED,
                snoozedUntil = newTarget
            )

            val conflict = findConflictingTask(newTarget, activeTasks.filter { it.id != focusedTask.id })
            val conflictNote = if (conflict != null) {
                " Vale notar que fica perto de ${stripClockSuffix(conflict.title)}."
            } else {
                ""
            }

            return AssistantTurnResult(
                spokenReply = "Pronto, ajustei $baseTitle para as $formatted.$conflictNote",
                brainSource = "Diálogo Contextual",
                actionSummary = "Horário ajustado: $updatedTitle",
                focusedTaskId = focusedTask.id,
                expectFollowUp = false,
                quickReplies = listOf("Muda para 30 min depois", "Deixa sem horário fixo"),
                alarmChanges = listOf(ScheduledAlarmChange(focusedTask.id, newTarget))
            )
        }

        return AssistantTurnResult(
            spokenReply = "Mantive $baseTitle como está. Se quiser cravar um horário, é só dizer a hora.",
            brainSource = "Diálogo Contextual",
            actionSummary = null,
            focusedTaskId = focusedTask.id,
            expectFollowUp = false,
            quickReplies = listOf("Às 18:00", "Às 20:00", "Quando chegar em casa"),
            alarmChanges = emptyList()
        )
    }

    private fun suggestSmartTimeForNewTask(
        task: Task,
        nowMillis: Long,
        isHomeWifi: Boolean
    ): Pair<String, List<String>> {
        val zoned = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
        val nextRoundHour = ((zoned.hour + 2).coerceAtMost(21)).let { String.format(Locale.US, "%02d:00", it) }
        val laterHour = ((zoned.hour + 4).coerceAtMost(22)).let { String.format(Locale.US, "%02d:00", it) }

        return when (task.contextTag) {
            ContextTag.PC, ContextTag.HOME -> {
                if (!isHomeWifi) {
                    "Anotei ${task.title}. Como você está fora, quer que eu te lembre assim que chegar no Wi-Fi de casa ou prefere marcar para as $nextRoundHour?" to
                        listOf("Quando chegar em casa", "Coloca às $nextRoundHour", "Deixa livre")
                } else {
                    "Anotei ${task.title}. Quer atacar daqui a 30 minutos, marcar às $nextRoundHour ou deixar na janela livre?" to
                        listOf("Daqui 30 minutos", "Coloca às $nextRoundHour", "Deixa livre")
                }
            }

            ContextTag.OUTSIDE -> {
                "Anotei ${task.title}. Quer cravar um horário — tipo $nextRoundHour ou $laterHour — ou prefere que eu escolha uma brecha livre pra te lembrar?" to
                    listOf("Coloca às $nextRoundHour", "Coloca às $laterHour", "Deixa livre")
            }

            else -> {
                "Anotei ${task.title}. Prefere marcar um horário exato, tipo $nextRoundHour, ou deixo para te cutucar na próxima brecha?" to
                    listOf("Coloca às $nextRoundHour", "Daqui 30 minutos", "Deixa livre")
            }
        }
    }

    private fun isFollowUpAdjustment(norm: String, rawInput: String, nowMillis: Long): Boolean {
        val adjustmentPrefixes = listOf(
            "coloca ", "marca ", "muda ", "mudar ", "altera ", "ajusta ",
            "joga ", "passa ", "melhor ", "pode ser ", "deixa ",
            "quando chegar", "sem horario", "sem hora", "janela livre",
            "daqui ", "as ", "para as "
        )
        if (adjustmentPrefixes.any { norm.startsWith(it) || norm.contains(" $it") }) {
            // Evita confundir com uma nova tarefa longa ("lembra de comprar leite às 18h")
            val newTaskCues = listOf("lembra", "lembre", "tenho que", "preciso", "comprar", "mandar", "ligar")
            if (newTaskCues.none { norm.contains(it) }) {
                return true
            }
        }
        // Se a frase inteira for basicamente um horário curto ("19:30", "às sete da noite", "18h")
        val wordCount = norm.split(Regex("\\s+")).size
        if (wordCount <= 6 && PortugueseTimeParser.extract(rawInput, nowMillis, zoneId) != null) {
            return true
        }
        return false
    }

    private fun isClosingOrThanks(norm: String): Boolean {
        val exactOrShort = setOf(
            "obrigado", "obrigada", "valeu", "so isso", "era so isso",
            "perfeito", "beleza", "show", "fechou", "tudo certo",
            "nao obrigado", "nao so isso", "pode manter assim", "assim ta bom",
            "ok", "ta bom", "certo"
        )
        val cleaned = norm.replace(Regex("[^a-z0-9\\s]"), "").replace(Regex("\\s+"), " ").trim()
        return cleaned in exactOrShort
    }

    private fun isGreeting(norm: String): Boolean {
        val cleaned = norm.replace(Regex("[^a-z0-9\\s]"), "").replace(Regex("\\s+"), " ").trim()
        val greetings = setOf(
            "oi", "ola", "oi atlas", "ola atlas", "fala atlas", "ei atlas",
            "bom dia", "bom dia atlas", "boa tarde", "boa tarde atlas",
            "boa noite", "boa noite atlas", "tudo bem", "como voce esta"
        )
        return cleaned in greetings
    }

    private fun findConflictingTask(targetMillis: Long, tasks: List<Task>): Task? {
        return tasks.firstOrNull { t ->
            val other = t.snoozedUntil
            other != null && abs(other - targetMillis) <= 25L * 60_000L
        }
    }

    private fun resolveTime24h(timeStr: String?, nowMillis: Long): Long? {
        if (timeStr.isNullOrBlank() || timeStr.equals("clear", ignoreCase = true)) return null
        val parts = timeStr.trim().split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull()?.takeIf { it in 0..23 } ?: return null
        val m = parts[1].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
        val zonedNow = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
        var target = zonedNow.with(LocalTime.of(h, m, 0, 0))
        if (target.toInstant().toEpochMilli() <= nowMillis) {
            target = target.plusDays(1)
        }
        return target.toInstant().toEpochMilli()
    }

    private fun stripClockSuffix(title: String): String {
        return title.replace(Regex("\\s*\\(\\d{2}:\\d{2}\\)$"), "").trim()
    }

    private fun formatTitleWithOptionalClock(baseTitle: String, targetMillis: Long?): String {
        val clean = stripClockSuffix(baseTitle)
        if (targetMillis == null) return Task.sanitizeTitle(clean)
        val hhmm = Instant.ofEpochMilli(targetMillis).atZone(zoneId).format(timeFormatter)
        return Task.sanitizeTitle("$clean ($hhmm)")
    }

    private fun buildSmartQuickReplies(expectFollowUp: Boolean, hasFocusedTask: Boolean): List<String> {
        return when {
            expectFollowUp && hasFocusedTask -> listOf("Às 18:00", "Às 20:00", "Quando chegar em casa", "Deixa livre")
            hasFocusedTask -> listOf("Muda para +30 min", "Deixa livre", "Como está meu dia?")
            else -> listOf("Como está meu dia?", "Ir na academia hoje")
        }
    }

    private fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input.lowercase(Locale.forLanguageTag("pt-BR")), Normalizer.Form.NFD)
        return Regex("\\p{InCombiningDiacriticalMarks}+").replace(decomposed, "").replace(Regex("\\s+"), " ").trim()
    }
}
