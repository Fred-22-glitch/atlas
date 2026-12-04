package com.alfredo.atlas.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alfredo.atlas.ai.AiBackendMode
import com.alfredo.atlas.diagnostics.AtlasLogEntry
import com.alfredo.atlas.diagnostics.AtlasLogger
import com.alfredo.atlas.diagnostics.LogCategory
import com.alfredo.atlas.diagnostics.LogLevel
import com.alfredo.atlas.diagnostics.SelfTestItem
import com.alfredo.atlas.service.ModelDownloadUiState
import com.alfredo.atlas.ui.theme.AtlasAmber
import com.alfredo.atlas.ui.theme.AtlasBorder
import com.alfredo.atlas.ui.theme.AtlasCyan
import com.alfredo.atlas.ui.theme.AtlasDanger
import com.alfredo.atlas.ui.theme.AtlasPrimary
import com.alfredo.atlas.ui.theme.AtlasSuccess
import com.alfredo.atlas.ui.theme.AtlasSurface
import com.alfredo.atlas.ui.theme.AtlasSurfaceHigh
import com.alfredo.atlas.ui.theme.AtlasTextPrimary
import com.alfredo.atlas.ui.theme.AtlasTextSecondary

@Composable
fun SystemAndLogsScreen(
    logEntries: List<AtlasLogEntry>,
    selfTestResults: List<SelfTestItem>,
    isRunningSelfTest: Boolean,
    isServiceRunning: Boolean,
    wifiStatusText: String,
    modelStatusText: String,
    downloadState: ModelDownloadUiState,
    activeVoiceName: String,
    autoFollowUpEnabled: Boolean,
    aiMode: AiBackendMode,
    ollamaUrl: String,
    ollamaModel: String,
    geminiKey: String,
    updaterRepo: String,
    installedVersion: String,
    statusBannerMessage: String,
    onRunSelfTest: () -> Unit,
    onToggleService: () -> Unit,
    onSaveHomeWifi: () -> Unit,
    onTestNudgeNow: () -> Unit,
    onToggleAutoFollowUp: (Boolean) -> Unit,
    onPickVoice: () -> Unit,
    onInstallAndroidVoices: () -> Unit,
    onManageLocalAi: () -> Unit,
    onSaveRemoteAiConfig: (AiBackendMode, String, String, String) -> Unit,
    onCheckUpdate: () -> Unit,
    onSaveRepo: (String) -> Unit
) {
    var subTab by rememberSaveable { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Text(
            text = "Sistema & Diagnóstico",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = AtlasTextPrimary,
            modifier = Modifier.padding(top = 8.dp, bottom = 8.dp)
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp)
        ) {
            FilterChip(
                selected = subTab == 0,
                onClick = { subTab = 0 },
                label = { Text("Logs & Autoteste (${logEntries.size})") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = AtlasPrimary,
                    selectedLabelColor = AtlasTextPrimary,
                    containerColor = AtlasSurface
                )
            )
            FilterChip(
                selected = subTab == 1,
                onClick = { subTab = 1 },
                label = { Text("Ajustes, Voz & IA") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = AtlasPrimary,
                    selectedLabelColor = AtlasTextPrimary,
                    containerColor = AtlasSurface
                )
            )
        }

        if (statusBannerMessage.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = AtlasSurfaceHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            ) {
                Text(
                    text = statusBannerMessage,
                    fontSize = 12.sp,
                    color = AtlasCyan,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        if (subTab == 0) {
            LogsAndSelfTestPane(
                logEntries = logEntries,
                selfTestResults = selfTestResults,
                isRunningSelfTest = isRunningSelfTest,
                onRunSelfTest = onRunSelfTest
            )
        } else {
            SettingsAndAiPane(
                isServiceRunning = isServiceRunning,
                wifiStatusText = wifiStatusText,
                modelStatusText = modelStatusText,
                downloadState = downloadState,
                activeVoiceName = activeVoiceName,
                autoFollowUpEnabled = autoFollowUpEnabled,
                aiMode = aiMode,
                ollamaUrl = ollamaUrl,
                ollamaModel = ollamaModel,
                geminiKey = geminiKey,
                updaterRepo = updaterRepo,
                installedVersion = installedVersion,
                onToggleService = onToggleService,
                onSaveHomeWifi = onSaveHomeWifi,
                onTestNudgeNow = onTestNudgeNow,
                onToggleAutoFollowUp = onToggleAutoFollowUp,
                onPickVoice = onPickVoice,
                onInstallAndroidVoices = onInstallAndroidVoices,
                onManageLocalAi = onManageLocalAi,
                onSaveRemoteAiConfig = onSaveRemoteAiConfig,
                onCheckUpdate = onCheckUpdate,
                onSaveRepo = onSaveRepo
            )
        }
    }
}

@Composable
private fun LogsAndSelfTestPane(
    logEntries: List<AtlasLogEntry>,
    selfTestResults: List<SelfTestItem>,
    isRunningSelfTest: Boolean,
    onRunSelfTest: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(null) }

    val filtered = if (selectedCategory == null) {
        logEntries
    } else {
        logEntries.filter { it.category.name == selectedCategory }
    }

    LazyColumn(
        contentPadding = PaddingValues(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        // Bloco de Autoteste no aparelho
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = AtlasSurface,
                border = BorderStroke(1.dp, AtlasBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Autoteste no Dispositivo",
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = AtlasTextPrimary
                            )
                            Text(
                                text = "Verifica SQLite, parser, AlarmManager, STT, TTS, JNI e Wi-Fi.",
                                fontSize = 11.sp,
                                color = AtlasTextSecondary
                            )
                        }
                        Button(
                            onClick = onRunSelfTest,
                            enabled = !isRunningSelfTest,
                            colors = ButtonDefaults.buttonColors(containerColor = AtlasPrimary),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (isRunningSelfTest) "Rodando…" else "Testar", fontSize = 12.sp)
                        }
                    }

                    if (selfTestResults.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        selfTestResults.forEach { item ->
                            Row(
                                verticalAlignment = Alignment.Top,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp)
                            ) {
                                Text(
                                    text = if (item.passed) "PASS" else "FAIL",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (item.passed) AtlasSuccess else AtlasDanger,
                                    modifier = Modifier.width(42.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${item.name} (${item.durationMs}ms)",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = AtlasTextPrimary
                                    )
                                    Text(
                                        text = item.detail,
                                        fontSize = 11.sp,
                                        color = AtlasTextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Barra de filtros e ações do console de Logs
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    item {
                        FilterChip(
                            selected = selectedCategory == null,
                            onClick = { selectedCategory = null },
                            label = { Text("TODOS", fontSize = 11.sp) }
                        )
                    }
                    items(LogCategory.entries) { cat ->
                        FilterChip(
                            selected = selectedCategory == cat.name,
                            onClick = { selectedCategory = cat.name },
                            label = { Text(cat.name, fontSize = 11.sp) }
                        )
                    }
                }

                IconButton(onClick = {
                    clipboard.setText(AnnotatedString(AtlasLogger.exportAllText()))
                }) {
                    Icon(Icons.Rounded.ContentCopy, "Copiar logs", tint = AtlasCyan)
                }

                IconButton(onClick = { AtlasLogger.clear() }) {
                    Icon(Icons.Rounded.DeleteOutline, "Limpar logs", tint = AtlasTextSecondary)
                }
            }
        }

        // Console de logs em tempo real
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = AtlasSurface,
                border = BorderStroke(1.dp, AtlasBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    if (filtered.isEmpty()) {
                        Text(
                            text = "Nenhum evento registrado para este filtro.",
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = AtlasTextSecondary
                        )
                    } else {
                        filtered.take(150).forEach { entry ->
                            val lineColor = when (entry.level) {
                                LogLevel.ERROR -> AtlasDanger
                                LogLevel.WARN -> AtlasAmber
                                LogLevel.INFO -> AtlasTextSecondary
                            }
                            Text(
                                text = entry.formatLine(),
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                fontFamily = FontFamily.Monospace,
                                color = lineColor,
                                modifier = Modifier.padding(vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsAndAiPane(
    isServiceRunning: Boolean,
    wifiStatusText: String,
    modelStatusText: String,
    downloadState: ModelDownloadUiState,
    activeVoiceName: String,
    autoFollowUpEnabled: Boolean,
    aiMode: AiBackendMode,
    ollamaUrl: String,
    ollamaModel: String,
    geminiKey: String,
    updaterRepo: String,
    installedVersion: String,
    onToggleService: () -> Unit,
    onSaveHomeWifi: () -> Unit,
    onTestNudgeNow: () -> Unit,
    onToggleAutoFollowUp: (Boolean) -> Unit,
    onPickVoice: () -> Unit,
    onInstallAndroidVoices: () -> Unit,
    onManageLocalAi: () -> Unit,
    onSaveRemoteAiConfig: (AiBackendMode, String, String, String) -> Unit,
    onCheckUpdate: () -> Unit,
    onSaveRepo: (String) -> Unit
) {
    var selectedModeId by rememberSaveable(aiMode.id) { mutableStateOf(aiMode.id) }
    var editOllamaUrl by rememberSaveable(ollamaUrl) { mutableStateOf(ollamaUrl) }
    var editOllamaModel by rememberSaveable(ollamaModel) { mutableStateOf(ollamaModel) }
    var editGeminiKey by rememberSaveable(geminiKey) { mutableStateOf(geminiKey) }
    var editRepo by rememberSaveable(updaterRepo) { mutableStateOf(updaterRepo) }

    LazyColumn(
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        // 1. Voz Masculina & Diálogo Contínuo
        item {
            SettingsCard("Voz do Atlas (pt-BR)") {
                Text("Voz ativa: $activeVoiceName", fontSize = 12.sp, color = AtlasTextSecondary)
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Reabrir microfone após perguntas", fontSize = 13.sp, color = AtlasTextPrimary)
                        Text("Permite responder ao Atlas sem tocar na tela.", fontSize = 11.sp, color = AtlasTextSecondary)
                    }
                    Switch(checked = autoFollowUpEnabled, onCheckedChange = onToggleAutoFollowUp)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onPickVoice,
                        colors = ButtonDefaults.buttonColors(containerColor = AtlasPrimary),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Escolher voz", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onInstallAndroidVoices,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Baixar vozes", fontSize = 12.sp)
                    }
                }
            }
        }

        // 2. Cérebro de IA (Qwen Offline + Opcional Ollama LAN / Gemini)
        item {
            SettingsCard("Cérebro da IA (Offline + Híbrido Opcional)") {
                Text(modelStatusText, fontSize = 12.sp, color = AtlasTextSecondary)
                if (downloadState is ModelDownloadUiState.Downloading) {
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { downloadState.percent / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = AtlasCyan
                    )
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = onManageLocalAi,
                    colors = ButtonDefaults.buttonColors(containerColor = AtlasSurfaceHigh),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (downloadState is ModelDownloadUiState.Downloading) {
                            "Cancelar download (${downloadState.percent}%)"
                        } else {
                            "Baixar / Gerenciar Qwen Offline (.gguf)"
                        },
                        color = AtlasCyan,
                        fontSize = 13.sp
                    )
                }

                Spacer(Modifier.height(12.dp))
                Text("Modo de operação:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AtlasTextPrimary)
                Spacer(Modifier.height(4.dp))
                AiBackendMode.entries.forEach { entry ->
                    FilterChip(
                        selected = selectedModeId == entry.id,
                        onClick = { selectedModeId = entry.id },
                        label = { Text(entry.label, fontSize = 11.sp) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (selectedModeId == AiBackendMode.OLLAMA_LAN.id) {
                    Spacer(Modifier.height(6.dp))
                    CompactField("URL Ollama LAN", editOllamaUrl) { editOllamaUrl = it }
                    Spacer(Modifier.height(6.dp))
                    CompactField("Modelo Ollama", editOllamaModel) { editOllamaModel = it }
                }

                if (selectedModeId == AiBackendMode.GEMINI_CLOUD.id || selectedModeId == AiBackendMode.AUTO.id) {
                    Spacer(Modifier.height(6.dp))
                    CompactField("Gemini API Key (opcional)", editGeminiKey) { editGeminiKey = it }
                }

                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        onSaveRemoteAiConfig(
                            AiBackendMode.fromId(selectedModeId),
                            editOllamaUrl,
                            editOllamaModel,
                            editGeminiKey
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Salvar configuração de IA", fontSize = 12.sp)
                }
            }
        }

        // 3. Contexto & Serviço Passivo
        item {
            SettingsCard("Serviço Passivo & Wi-Fi de Casa (Sem GPS)") {
                Text(
                    text = if (isServiceRunning) "Serviço passivo: Ativo" else "Serviço passivo: Parado",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isServiceRunning) AtlasSuccess else AtlasAmber
                )
                Spacer(Modifier.height(4.dp))
                Text(wifiStatusText, fontSize = 12.sp, color = AtlasTextSecondary)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onToggleService,
                        colors = ButtonDefaults.buttonColors(containerColor = AtlasPrimary),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isServiceRunning) "Parar serviço" else "Iniciar serviço", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onTestNudgeNow,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Testar cutucada", fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = onSaveHomeWifi,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Definir Wi-Fi atual como Casa", fontSize = 12.sp)
                }
            }
        }

        // 4. Atualização Remota (GitHub Releases sem limite de API)
        item {
            SettingsCard("Atualizações (v$installedVersion)") {
                CompactField("Repositório GitHub (usuario/repo)", editRepo) { editRepo = it }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            onSaveRepo(editRepo)
                            onCheckUpdate()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AtlasPrimary),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Verificar atualização", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = AtlasSurface,
        border = BorderStroke(1.dp, AtlasBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = AtlasTextPrimary)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun CompactField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = 11.sp) },
        singleLine = true,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = AtlasPrimary,
            unfocusedBorderColor = AtlasBorder,
            focusedTextColor = AtlasTextPrimary,
            unfocusedTextColor = AtlasTextPrimary
        ),
        modifier = Modifier.fillMaxWidth()
    )
}
