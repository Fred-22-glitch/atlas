package com.alfredo.atlas.ai

import com.alfredo.atlas.data.ChatMessage
import com.alfredo.atlas.data.ChatRole
import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.Task
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class AssistantAgendaAction(
    val op: String, // create | reschedule | complete | interrupt | delete
    val taskId: Long? = null,
    val title: String? = null,
    val time24h: String? = null, // HH:mm ou "clear"
    val delayMinutes: Int? = null,
    val contextTag: ContextTag? = null,
    val urgency: Int? = null
)

data class ParsedAssistantTurn(
    val spokenReply: String,
    val actions: List<AssistantAgendaAction>,
    val expectFollowUp: Boolean
)

object AtlasAssistantProtocol {

    private val THINK_REGEX = Regex("<think>.*?</think>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val ACTION_TAG_REGEX = Regex("<action>(.*?)</action>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")
    private val DATE_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy (EEEE)")

    fun buildSystemPrompt(
        nowMillis: Long,
        isHomeWifi: Boolean,
        activeTasks: List<Task>,
        focusedTaskId: Long?,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val zoned = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
        val locationStr = if (isHomeWifi) "Em casa (Wi-Fi doméstico)" else "Fora de casa / na rua"
        val agendaText = if (activeTasks.isEmpty()) {
            "Nenhuma pendência ativa."
        } else {
            activeTasks.take(12).joinToString("\n") { t ->
                val sched = t.snoozedUntil?.takeIf { it > nowMillis }?.let {
                    Instant.ofEpochMilli(it).atZone(zoneId).format(TIME_FMT)
                } ?: "janela livre"
                val focusMark = if (t.id == focusedTaskId) " [EM FOCO NA CONVERSA]" else ""
                "- id=${t.id} | \"${t.title}\" | horário=$sched | contexto=${t.contextTag.dbValue} | urg=${t.urgency} | status=${t.status.dbValue}$focusMark"
            }
        }

        return """
Você é o Atlas, assistente pessoal masculino, inteligente, direto e parceiro do Alfredo no POCO F7.
Fale SEMPRE em português do Brasil natural, conciso (1 a 3 frases curtas, ideal para voz), sem emojis e sem markdown.

Contexto atual:
- Data/Hora: ${zoned.format(DATE_FMT)} às ${zoned.format(TIME_FMT)}
- Localização: $locationStr
- Agenda ativa:
$agendaText

Como agir como um verdadeiro assistente:
1. Converse naturalmente! Se o usuário pedir algo sem horário e fizer sentido sugerir um horário ou contexto (ex.: fim da tarde, ou ao chegar em casa), anote e faça UMA pergunta curta sugerindo o ajuste.
2. Se o usuário responder ajustando o horário (ex.: "coloca às 19h30", "melhor depois", "deixa quando chegar em casa"), altere a pendência [EM FOCO NA CONVERSA] usando op="reschedule" — NUNCA crie uma tarefa duplicada!
3. Se houver conflito de horário próximo na agenda, avise e sugira alternativa.
4. Se o usuário apenas agradecer ("valeu", "obrigado", "só isso") ou conversar, responda naturalmente sem emitir <action>.
5. Sempre que precisar criar ou alterar itens da agenda, inclua ao final da sua resposta um ou mais blocos XML exatos neste formato:
<action>{"op":"create","title":"Ir na academia","time":"18:00","context":"outside","urgency":2}</action>
<action>{"op":"reschedule","id":3,"time":"19:30","context":"outside"}</action>
<action>{"op":"reschedule","id":3,"time":"clear","context":"home"}</action>
<action>{"op":"complete","id":3}</action>
<action>{"op":"interrupt","id":3}</action>
<action>{"op":"delete","id":3}</action>
Valores válidos para "context": "home", "outside", "pc", "quick", "any". Para sem hora fixa use "time":"clear".
""".trimIndent()
    }

    fun buildUserConversationPrompt(
        recentHistory: List<ChatMessage>,
        currentUserMessage: String
    ): String {
        val historyBlock = if (recentHistory.isEmpty()) {
            ""
        } else {
            val lines = recentHistory.takeLast(6).joinToString("\n") { msg ->
                val who = if (msg.role == ChatRole.USER) "Usuário" else "Atlas"
                "$who: ${msg.content}"
            }
            "Histórico recente:\n$lines\n\n"
        }
        return "/no_think\n${historyBlock}Mensagem atual do usuário: \"${currentUserMessage.trim()}\""
    }

    fun parseModelTurn(rawOutput: String): ParsedAssistantTurn? {
        val withoutThink = THINK_REGEX.replace(rawOutput, "").trim()
        if (withoutThink.isEmpty()) return null

        val actions = mutableListOf<AssistantAgendaAction>()
        for (match in ACTION_TAG_REGEX.findAll(withoutThink)) {
            parseSingleActionJson(match.groupValues[1])?.let(actions::add)
        }

        val cleanSpeech = ACTION_TAG_REGEX.replace(withoutThink, "")
            .replace("```json", "")
            .replace("```", "")
            .replace(Regex("[\\p{So}\\p{Cs}]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('"')

        if (cleanSpeech.isEmpty() && actions.isEmpty()) return null

        val spoken = cleanSpeech.ifEmpty { "Pronto, atualizei sua agenda." }
        return ParsedAssistantTurn(
            spokenReply = spoken,
            actions = actions,
            expectFollowUp = spoken.trimEnd().endsWith("?")
        )
    }

    internal fun parseSingleActionJson(jsonText: String): AssistantAgendaAction? {
        val op = extractJsonStringValue(jsonText, "op")?.lowercase()?.trim() ?: return null
        val id = extractJsonIntValue(jsonText, "id")?.toLong()?.takeIf { it > 0L }
        val title = extractJsonStringValue(jsonText, "title")?.trim()?.takeIf { it.isNotEmpty() }
        val time = extractJsonStringValue(jsonText, "time")?.trim()?.takeIf { it.isNotEmpty() }
        val delayMin = extractJsonIntValue(jsonText, "delay_min")
        val contextStr = extractJsonStringValue(jsonText, "context")?.trim()
        val urgency = extractJsonIntValue(jsonText, "urgency")?.coerceIn(1, 3)

        val tag = contextStr?.let { raw ->
            ContextTag.entries.firstOrNull { it.dbValue.equals(raw, ignoreCase = true) }
        }

        return AssistantAgendaAction(
            op = op,
            taskId = id,
            title = title,
            time24h = time,
            delayMinutes = delayMin,
            contextTag = tag,
            urgency = urgency
        )
    }

    fun extractJsonStringValue(json: String, key: String): String? {
        val pattern = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
        val match = pattern.find(json) ?: return null
        return unescapeJson(match.groupValues[1])
    }

    fun extractJsonIntValue(json: String, key: String): Int? {
        val pattern = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(-?\\d+)")
        return pattern.find(json)?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun unescapeJson(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i++]
            if (ch == '\\' && i < raw.length) {
                when (val esc = raw[i++]) {
                    '"', '\\', '/' -> sb.append(esc)
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> if (i + 4 <= raw.length) {
                        raw.substring(i, i + 4).toIntOrNull(16)?.let { sb.append(it.toChar()) }
                        i += 4
                    }
                    else -> sb.append(esc)
                }
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }
}
