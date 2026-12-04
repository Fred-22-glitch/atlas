# GEMINI.md — Atlas (Secretária Pessoal 100% Embarcada no POCO F7)

## 0. Regras Operacionais e Workflow do Agente

1. **Pergunte Apenas o Essencial:** Faça perguntas diretas e estritamente necessárias sobre o objetivo e decisões críticas do projeto, sem rodeios.
2. **Aprovação Explícita Antes de Alterar:** Nunca faça mudanças estruturais, crie/modifique arquivos ou altere escopo sem antes apresentar o plano da etapa e pedir confirmação explícita.
3. **Seleção Dinâmica de Modelo por Complexidade:** Alterne automaticamente o modelo conforme a dificuldade da etapa (quando suportado, ex.: delegação a subagentes):
   - *Tarefas simples / boilerplate / ajustes pontuais:* usar modelo rápido e leve.
   - *Arquitetura / lógica de decisão / depuração complexa / integração JNI:* escalar automaticamente para modelo mais capaz.
4. **Desenvolvimento Dividido por Fases:** Execute o projeto em fases pequenas, testáveis e sequenciais, avançando para a próxima apenas após validação da anterior.
5. **Prioridade a Soluções Nativas Leves:** Sempre preferir APIs nativas do Android e bibliotecas leves em vez de dependências pesadas ou frameworks externos desnecessários.
6. **Fonte Única de Contexto (`GEMINI.md`):** Manter todo o contexto exclusivamente neste arquivo `GEMINI.md` (não criar arquivos paralelos como `contexto.md`). Ao final de cada fase concluída, atualizar obrigatoriamente a Seção 8 registrando o status atual, o que foi implementado e o próximo passo.
7. **Sem Emulador no Desenvolvimento:** Nunca iniciar emulador Android. Compilar o `.apk` localmente e testar no dispositivo físico (POCO F7) instalando o APK (sem necessidade de cabo USB).

---

## 1. Visão Geral & Objetivo

**Atlas** é uma assistente pessoal privada, 100% offline e embarcada exclusivamente no **POCO F7** (sem dependência de servidor externo, PC desktop ou rede local). Funciona como uma secretária passiva: captura micro-pendências por voz direta sob demanda ou texto rápido, aprende janelas de rotina silenciosamente e envia cutucadas curtas nos momentos oportunos — **sem horários fixos rígidos** e **sem executar ações externas no sistema**.

### Casos de Uso Principais
- *"Lembra de guardar a chave na mochila"* → lembrete físico/transição (`home` / saída).
- *"Lembra de atualizar o projeto Station Notes"* / *"limpar o PC do servidor"* → lembrete contextual quando conectado ao Wi-Fi de casa (`pc` / `home`).
- *"Tenho que mandar mensagem para a orientadora"* / *"checar e-mail importante da faculdade"* → lembrete rápido (`quick`) em janela livre.
- **Gestão de interrupções:** quando o usuário inicia uma tarefa e precisa parar por alguma emergência, a tarefa é marcada como `interrupted` para retomada prioritária na próxima brecha disponível.

---

## 2. Regras Invioláveis de Segurança e Privacidade

1. **Zero Permissão Invasiva:** Proibido solicitar ou utilizar `READ_SMS`, `READ_CONTACTS`, `ACCESS_FINE_LOCATION`, `READ_EXTERNAL_STORAGE` ou leitura de notificações de terceiros.
2. **Permissões Permitidas:** Apenas `INTERNET` (uso exclusivo sob ação explícita do usuário para checar/baixar atualização no GitHub Releases ou baixar o modelo Qwen `.gguf` no botão *Instalar IA*), `ACCESS_NETWORK_STATE`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` (e `FOREGROUND_SERVICE_MICROPHONE` somente se a captura de áudio ocorrer via serviço), `RECEIVE_BOOT_COMPLETED` (retomar o serviço passivo após reinicialização) e `REQUEST_INSTALL_PACKAGES` (autoatualização do APK via `FileProvider` em diretório interno do app).
3. **Execução Estritamente Passiva:** O Atlas nunca envia e-mails, não altera arquivos do usuário, não cria eventos em agendas externas e não executa comandos no aparelho. Ele apenas registra pendências, classifica contexto e emite cutucadas curtas por notificação ou voz.
4. **100% Embarcado no Dispositivo:** Todo o banco de dados (`SQLite`) e a inferência do modelo rodam localmente dentro do próprio POCO F7. Nenhum dado pessoal sai do telefone.

---

## 3. Arquitetura Técnica & Stack (Standalone POCO F7)

- **Plataforma:** Android Nativo em **Kotlin** (Coroutines, **SQLite puro via `SQLiteOpenHelper`**, **XML + ViewBinding** para UI minimalista de baixo consumo de RAM e compilação rápida, `ForegroundService` leve, `BroadcastReceiver` dinâmico para desbloqueio de tela, `ConnectivityManager`/`LinkProperties` sem GPS, reconhecimento de voz offline e síntese de voz `TextToSpeech` em `pt-BR`).
- **Pacote Base:** `com.alfredo.atlas`
- **Detecção de Wi-Fi Doméstico Sem GPS:** Uso de assinatura combinada via `LinkProperties` (sub-rede IPv4 + IP do gateway + servidores DNS + prefixo IPv6 quando disponível), evitando falsos positivos em roteadores comuns (`192.168.0.x`/`192.168.1.x`).
- **Captura por Voz — Direta Sob Demanda (Sem Palavra de Ativação):** Sem escuta 24h em segundo plano e sem wake word. O microfone só é ativado explicitamente pelo usuário (botão na tela principal, ação na notificação persistente ou Quick Settings Tile), capturando o comando falado diretamente em `pt-BR`.
- **Motor de IA Local (POCO F7) com Degradação Graciosa:**
  - **Inferência Embarcada Sob Demanda:** Modelo compacto da família **Qwen** (3B ou 4B quantizado em Q4_K_M) rodando localmente no próprio POCO F7 via `llama.cpp` (JNI) ou engine nativa leve, com **lazy load** e descarregamento após ociosidade (nunca residente 24h na RAM do serviço).
  - **Separação de Distribuição:** O arquivo `.gguf` fica no armazenamento interno do app (`filesDir/models/`), nunca embutido no `.apk`.
  - **Saída Estruturada Confiável:** Uso de GBNF grammar (quando disponível no runner) para garantir JSON estrito e desativação de modo *thinking* caso seja utilizada a família Qwen3.
  - **Fallback Determinístico (Sem LLM):** Caso o modelo local não esteja carregado ou durante as fases iniciais (Fases 1 a 3), o app processa e salva tarefas instantaneamente via heurística leve de palavras-chave, sem travar ou depender de LLM.
- **Atualização via GitHub Releases (Botão Único):**
  - Tela/botão discreto *"Verificar atualização"* que consulta a API pública de *Releases* do repositório GitHub do projeto (`api.github.com/repos/{usuario}/{repo}/releases/latest`), compara `versionCode`/`versionName` com o app instalado, baixa o `.apk` mais recente para diretório interno do app e abre o instalador padrão do Android via `FileProvider`.

### Estrutura de Pacotes Esperada
- `core`: Motor de decisão de cutucadas (`NudgeDecisionEngine`).
- `context`: Detector de Wi-Fi doméstico por assinatura de rede (`HomeNetworkDetector`) e listener de desbloqueio de tela (`UserPresenceReceiver`).
- `data`: Persistência local SQLite puro (`AtlasDbHelper` e repositórios para `tasks` e `routine_signals`).
- `llm`: Runner local embarcado no POCO F7 (`LocalPhoneModelRunner`), fallback determinístico e contratos de prompt.
- `service`: Serviço em segundo plano (`AtlasForegroundService`) e notificações interativas com botões de ação rápida.
- `voice`: Controlador de voz offline sob demanda (`VoiceIOController`).
- `updater`: Verificador leve de versão e instalador de APK via GitHub Releases (`GitHubAppUpdater`).
- `ui`: Interface enxuta em XML + ViewBinding.

---

## 4. Modelo de Dados (SQLite)

### Tabela `tasks` (Fila Viva de Pendências)
- `id`: Chave primária autoincremental.
- `title`: Resumo direto da ação (máximo de 60 caracteres).
- `raw_input`: Frase original falada ou digitada pelo usuário.
- `context_tag`: Categoria de contexto (`home`, `outside`, `pc`, `quick`, `any`).
- `urgency`: Nível de prioridade (`1` = quando der, `2` = importante, `3` = crítico ou interrompido).
- `status`: Estado atual (`open`, `interrupted`, `snoozed`, `done`).
- `nudge_text`: Texto curto opcional (máx. 18 palavras) pré-gerado na captura para evitar carregar o LLM no momento do desbloqueio.
- `created_at`: Timestamp de criação.
- `last_nudged_at`: Timestamp da última cutucada emitida.
- `snoozed_until`: Timestamp limite enquanto a tarefa estiver adiada.
- `nudge_count`: Quantidade de vezes que a tarefa já foi lembrada sem conclusão.

### Tabela `routine_signals` (Aprendizado Passivo de Janelas)
- `id`: Chave primária autoincremental.
- `timestamp`: Momento exato do sinal.
- `hour_of_day`: Hora do dia (`0` a `23`).
- `day_of_week`: Dia da semana (`1` a `7`).
- `is_home_wifi`: Indicador binário se o aparelho estava na rede Wi-Fi de casa (`0` ou `1`).
- `event_type`: Tipo de evento (`unlock`, `wifi_home_on`, `wifi_home_off`, `nudge_accepted`, `nudge_ignored` — cobrindo descarte manual ou expiração sem resposta).
- `task_id`: Referência opcional à tarefa associada ao evento.

---

## 5. Lógica de Decisão ("Quando Lembrar Sem Hora Fixa")

1. **Aprendizado Silencioso de Rotina:** O sistema calcula a taxa de resposta positiva por faixa horária e dia da semana usando `nudge_accepted / (nudge_accepted + nudge_ignored)` em `routine_signals`. Em horários com **ao menos 5 amostras** e taxa de aceitação inferior a 25%, cutucadas normais são suprimidas automaticamente (exceto itens de urgência `3` ou status `interrupted`).
2. **Pontuação Dinâmica de Prioridade:**
   - Pontuação base proporcional à urgência (`urgency * 25`).
   - Bônus de retomada (`+40`) para tarefas marcadas como `interrupted`.
   - Afinidade de contexto: tarefas `pc` e `home` ganham peso no Wi-Fi de casa e são penalizadas na rua; tarefas `outside` ganham peso fora de casa.
   - Envelhecimento suave (`+2` pontos por hora parada, com teto de 24h) para evitar esquecimento eterno.
   - Controle anti-spam: cooldown mínimo de **45 minutos** entre cutucadas da mesma tarefa, **cooldown global mínimo de 15 minutos** entre quaisquer cutucadas e penalidade progressiva (`-15` pontos) a cada cutucada ignorada.
   - Limiar de disparo: a notificação só ocorre se a melhor tarefa atingir pontuação mínima (`>= 50`).

---

## 6. Contratos de Prompt para o Qwen (Embarcado)

1. **Triagem de Entrada (Saída JSON Estrita):**
   - Deve transformar a fala natural em um objeto JSON válido sem qualquer texto adicional, contendo: `title` (máx. 60 caracteres), `context_tag` (`home`, `outside`, `pc`, `quick`, `any`), `urgency` (`1`, `2`, `3`), `status` (`open` ou `interrupted`) e `delay_minutes` (inteiro indicando adiamento imediato caso o usuário diga que está ocupado agora).
2. **Gerador de Cutucada Curta (Nudge):**
   - Deve gerar **uma única frase curta de no máximo 18 palavras**, em português do Brasil, tom discreto, objetivo e leal (estilo Atlas), sem saudações longas, sem listas e sem emojis.
   - Executado preferencialmente no momento da captura (armazenado em `nudge_text`), com fallback em template determinístico leve caso o modelo não esteja carregado.

---

## 7. Fases de Implementação

- **Fase 1 — Fundação & Banco Local:** Criar `.geminiignore`, estruturar o projeto Android Kotlin nativo leve (`com.alfredo.atlas`, XML + ViewBinding, sem Room/KSP), configurar permissões mínimas Android 14+, implementar a camada SQLite puro (`tasks` e `routine_signals`), o parser determinístico de fallback e testes unitários.
- **Fase 2 — Contexto & Serviço Passivo:** Implementar `HomeNetworkDetector` (assinatura `LinkProperties`), `UserPresenceReceiver` (desbloqueio), `NudgeDecisionEngine` (com proteção de *cold start* e cooldown global) e `AtlasForegroundService` com notificação interativa (`Feito`, `Adiar 30m`, `Interrompido`).
- **Fase 3 — Voz Offline Sob Demanda:** Implementar `VoiceIOController` (ativado apenas por botão/atalho/Quick Settings Tile, sem escuta 24h e sem palavra de ativação) para captura direta e resposta rápida em `pt-BR`.
- **Fase 4 — Modelo Local Embarcado no POCO F7:** Integrar o runner local da família Qwen (3B/4B Q4_K_M) com lazy load/unload e arquivo `.gguf` externo ao APK, mantendo o fallback determinístico caso o modelo não esteja carregado.
- **Fase 5 — Interface Minimalista, Updater GitHub & Validação via APK:** Criar tela enxuta de captura/listagem em XML + ViewBinding, implementar o botão de atualização via GitHub Releases (`GitHubAppUpdater` com `FileProvider`) e validar o fluxo completo instalando o APK no POCO F7.

---

## 8. Status Atual do Projeto

- **Fase Atual:** Reformulação completa **Atlas `v1.0.0`** (`versionCode = 10`) concluída, validada e publicada no GitHub Releases (`Fred-22-glitch/atlas`).
- **Concluído:**
  - **Arquitetura de Velocidade + IA em Segundo Plano:** A captura de voz abre imediatamente (zero bloqueio no LLM), processa comandos em `< 50 ms` via `core/AtlasCommandProcessor` (anotar, consultar pendências, concluir, adiar, interromper), responde na hora em voz masculina `pt-BR` e dispara o enriquecimento assíncrono pelo Qwen local em segundo plano (até 3 min no máximo) dentro do `AtlasForegroundService`, atualizando título/contexto/urgência/cutucada no SQLite com lazy load e descarregamento após 2 min de ociosidade.
  - **Motor Híbrido Real (Alarme Exato + Janela Inteligente):**
    - `llm/PortugueseTimeParser`: horários por extenso e dígitos em `pt-BR`, AM/PM exato (`"três e trinta e nove da tarde"` → `15:39`), horário futuro mais próximo quando sem período, e modo oportunista sem alarme para lembretes abertos (*"ir na academia hoje"*).
    - `service/AtlasReminderScheduler` + `service/ScheduledReminderReceiver`: agendamento real via `AlarmManager.setAndAllowWhileIdle` (sobrevive a Doze e reinicialização via `BootCompletedReceiver`).
    - Avaliação oportunista no desbloqueio de tela, transições de Wi-Fi de casa (`HomeNetworkDetector` sem GPS) e checagem periódica leve a cada 20 min quando a tela estiver interativa.
  - **Voz Masculina & Seletor Real (`voice`):** `MaleVoiceSelector` + `VoiceIOController` com seleção persistente de voz masculina `pt-BR` offline, listagem com teste ao vivo em Ajustes e atalho para baixar pacotes de voz do Android.
  - **Download Resiliente da IA em Segundo Plano:** `AtlasForegroundService` + `ModelDownloadStateHolder` com notificação de progresso e botão cancelar (não morre ao minimizar/bloquear), oferecendo **Qwen 2.5 3B (`Q4_K_M`, ~1,96 GB)**, **Qwen 2.5 1.5B (`Q4_K_M`, ~1,04 GB)** ou importação `.gguf` local em `filesDir/models/`.
  - **Nova Interface Limpa + Tela de Ajustes:** `MainActivity` redesenhada com safe insets, onboarding em 1 toque (*Ativar agora*), orbe central de voz (`148dp`), balão de resposta do Atlas, botão **Instalar IA** com progresso em tempo real e fila viva de pendências; controles técnicos movidos para `SettingsActivity`.
  - **Updater GitHub Sem Limite de API:** `GitHubAppUpdater` + `GitHubReleaseParser` usando redirect web `github.com/{repo}/releases/latest` → `expanded_assets/{tag}` (evita erro HTTP 403/CGNAT da `api.github.com`), mantendo a API JSON apenas como fallback.
  - **Validação Final (`v1.0.0`, sem emulador):** **50/50 testes unitários JUnit aprovados** em 11 suítes (`AtlasCommandProcessorTest` 5/5, `AtlasModelsTest` 3/3, `DeterministicTaskParserTest` 9/9, `GitHubReleaseParserTest` 5/5, `LlmTriageJsonParserTest` 5/5, `LocalPhoneModelRunnerTest` 2/2, `MaleVoiceSelectorTest` 2/2, `NetworkSignatureMatcherTest` 4/4, `NudgeDecisionEngineTest` 7/7, `PortugueseTimeParserTest` 4/4, `VoiceResponseFormatterTest` 4/4) e APK `arm64-v8a` gerado (`app/build/outputs/apk/debug/app-debug.apk`, 10,34 MB).
- **Próximo Passo:** Instalar a **`v1.0.0`** no POCO F7 pelo link direto da Release no GitHub (ou `app/atlas-v1.0.0.zip`). A partir da `v1.0.0`, o botão **Verificar atualização** em **Ajustes** não depende mais do limite de API do GitHub.
