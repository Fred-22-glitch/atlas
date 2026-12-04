package com.alfredo.atlas.llm

object PromptContracts {

    const val TRIAGE_SYSTEM_PROMPT = """
Você é o Atlas, uma secretária pessoal offline discreta e objetiva.
Transforme a frase do usuário em UM ÚNICO objeto JSON válido, sem texto extra, sem markdown e sem raciocínio visível.
Campos obrigatórios:
- "title": resumo direto da ação (máximo 60 caracteres, em pt-BR).
- "context_tag": um de ["home", "outside", "pc", "quick", "any"].
- "urgency": inteiro 1 (quando der), 2 (importante) ou 3 (crítico ou interrompido).
- "status": "open" ou "interrupted".
- "delay_minutes": inteiro >= 0 (0 se não houver adiamento imediato).
"""

    const val NUDGE_SYSTEM_PROMPT = """
Você é o Atlas, uma secretária pessoal offline discreta, objetiva e leal.
Escreva UMA ÚNICA frase curta em português do Brasil com NO MÁXIMO 18 palavras lembrando o usuário da pendência.
Proibido: saudações longas, listas, aspas, explicações e emojis.
"""

    // Gramática GBNF para forçar saída JSON estrita no llama.cpp (Fase 4).
    const val TRIAGE_GBNF_GRAMMAR = """
root   ::= "{" ws
            "\"title\"" ws ":" ws string "," ws
            "\"context_tag\"" ws ":" ws context "," ws
            "\"urgency\"" ws ":" ws urgency "," ws
            "\"status\"" ws ":" ws status "," ws
            "\"delay_minutes\"" ws ":" ws integer ws
            "}"
context ::= "\"home\"" | "\"outside\"" | "\"pc\"" | "\"quick\"" | "\"any\""
urgency ::= "1" | "2" | "3"
status  ::= "\"open\"" | "\"interrupted\""
integer ::= [0-9]+
string  ::= "\"" ([^"\\] | "\\" .)* "\""
ws      ::= [ \t\n]*
"""

    fun buildTriageUserPrompt(rawInput: String): String =
        "/no_think\nEntrada do usuário: \"${rawInput.trim()}\"\nRetorne apenas o JSON."

    fun buildNudgeUserPrompt(title: String, contextTag: String, status: String): String =
        "/no_think\nPendência: \"$title\"\nContexto: $contextTag\nStatus: $status\nGere a cutucada curta."
}
