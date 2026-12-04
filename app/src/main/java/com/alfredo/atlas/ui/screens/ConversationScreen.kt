package com.alfredo.atlas.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alfredo.atlas.data.ChatMessage
import com.alfredo.atlas.data.ChatRole
import com.alfredo.atlas.service.ModelDownloadUiState
import com.alfredo.atlas.ui.components.AtlasVoiceOrb
import com.alfredo.atlas.ui.theme.AtlasAmber
import com.alfredo.atlas.ui.theme.AtlasBorder
import com.alfredo.atlas.ui.theme.AtlasCyan
import com.alfredo.atlas.ui.theme.AtlasPrimary
import com.alfredo.atlas.ui.theme.AtlasSuccess
import com.alfredo.atlas.ui.theme.AtlasSurface
import com.alfredo.atlas.ui.theme.AtlasSurfaceHigh
import com.alfredo.atlas.ui.theme.AtlasTextPrimary
import com.alfredo.atlas.ui.theme.AtlasTextSecondary
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val CHAT_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")

@Composable
fun ConversationScreen(
    messages: List<ChatMessage>,
    isServiceRunning: Boolean,
    isHomeWifi: Boolean,
    activeBrainLabel: String,
    hasInstalledAiModel: Boolean,
    downloadState: ModelDownloadUiState,
    isListening: Boolean,
    isSpeaking: Boolean,
    isProcessingTurn: Boolean,
    partialTranscript: String,
    rmsLevel: Float,
    quickReplies: List<String>,
    onQuickActivateService: () -> Unit,
    onOrbClick: () -> Unit,
    onSendMessage: (String, Boolean) -> Unit,
    onInstallAiClick: () -> Unit,
    onCancelDownloadClick: () -> Unit,
    onClearChat: () -> Unit
) {
    var textDraft by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size, partialTranscript, isProcessingTurn) {
        val total = messages.size + (if (partialTranscript.isNotBlank() || isProcessingTurn) 1 else 0)
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        // Cabeçalho compacto com status ao vivo
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Atlas",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = AtlasTextPrimary
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (isServiceRunning) AtlasSuccess else AtlasAmber)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = buildString {
                            append(if (isHomeWifi) "Em casa" else "Na rua")
                            append(" • ")
                            append(activeBrainLabel)
                        },
                        fontSize = 12.sp,
                        color = AtlasTextSecondary
                    )
                }
            }

            if (messages.isNotEmpty()) {
                IconButton(onClick = onClearChat) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteSweep,
                        contentDescription = "Limpar conversa",
                        tint = AtlasTextSecondary
                    )
                }
            }
        }

        // Banner único caso o serviço passivo ainda não tenha sido ativado
        if (!isServiceRunning) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = AtlasSurface,
                border = BorderStroke(1.dp, AtlasPrimary.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Ativar monitoramento inteligente",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = AtlasTextPrimary
                        )
                        Text(
                            text = "Permite cutucadas e alarmes em segundo plano.",
                            fontSize = 12.sp,
                            color = AtlasTextSecondary
                        )
                    }
                    Button(
                        onClick = onQuickActivateService,
                        colors = ButtonDefaults.buttonColors(containerColor = AtlasPrimary),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text("Ativar", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Cartão enxuto de download / instalação da IA (some quando já instalado, exceto durante download)
        if (downloadState is ModelDownloadUiState.Downloading) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = AtlasSurface,
                border = BorderStroke(1.dp, AtlasCyan.copy(alpha = 0.4f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Baixando ${downloadState.preset.displayName.substringBefore(" (")} (${downloadState.percent}%)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AtlasTextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onCancelDownloadClick,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text("Cancelar", fontSize = 12.sp, color = AtlasAmber)
                        }
                    }
                    LinearProgressIndicator(
                        progress = { downloadState.percent / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = AtlasCyan,
                        trackColor = AtlasSurfaceHigh
                    )
                }
            }
        } else if (!hasInstalledAiModel) {
            Surface(
                onClick = onInstallAiClick,
                shape = RoundedCornerShape(12.dp),
                color = AtlasSurface,
                border = BorderStroke(1.dp, AtlasBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        tint = AtlasCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Instalar cérebro Qwen 3 4B offline (opcional)",
                        fontSize = 12.sp,
                        color = AtlasCyan,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    Text("Baixar", fontSize = 12.sp, color = AtlasTextSecondary)
                }
            }
        }

        // Lista viva de diálogo
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (messages.isEmpty() && partialTranscript.isBlank()) {
                item {
                    WelcomeHeroCard()
                }
            }

            items(messages, key = { it.id }) { msg ->
                ChatBubbleItem(msg)
            }

            if (partialTranscript.isNotBlank()) {
                item {
                    LiveTranscriptBubble(partialTranscript)
                }
            } else if (isProcessingTurn) {
                item {
                    ThinkingBubble()
                }
            }
        }

        // Chips inteligentes de resposta rápida
        if (quickReplies.isNotEmpty()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(quickReplies) { suggestion ->
                    AssistChip(
                        onClick = { onSendMessage(suggestion, false) },
                        label = { Text(suggestion, fontSize = 12.sp) },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = AtlasSurfaceHigh,
                            labelColor = AtlasTextPrimary
                        ),
                        border = BorderStroke(1.dp, AtlasBorder)
                    )
                }
            }
        }

        // Doca inferior: Orbe Central + Campo de mensagem
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp, bottom = 8.dp)
        ) {
            AtlasVoiceOrb(
                isListening = isListening,
                isSpeaking = isSpeaking,
                isProcessing = isProcessingTurn,
                rmsLevel = rmsLevel,
                size = 78.dp,
                onClick = onOrbClick
            )

            Text(
                text = when {
                    isListening -> "Ouvindo… toque para concluir"
                    isSpeaking -> "Atlas falando… toque para interromper"
                    isProcessingTurn -> "Atlas pensando…"
                    else -> "Toque no orbe para conversar"
                },
                fontSize = 12.sp,
                color = if (isListening) AtlasAmber else AtlasTextSecondary,
                modifier = Modifier.padding(bottom = 6.dp)
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = textDraft,
                    onValueChange = { textDraft = it },
                    placeholder = {
                        Text("Converse ou ajuste um horário…", fontSize = 13.sp, color = AtlasTextSecondary)
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = AtlasSurface,
                        unfocusedContainerColor = AtlasSurface,
                        focusedBorderColor = AtlasPrimary,
                        unfocusedBorderColor = AtlasBorder,
                        focusedTextColor = AtlasTextPrimary,
                        unfocusedTextColor = AtlasTextPrimary
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            val clean = textDraft.trim()
                            if (clean.isNotEmpty()) {
                                textDraft = ""
                                onSendMessage(clean, false)
                            }
                        }
                    ),
                    modifier = Modifier.weight(1f)
                )

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    onClick = {
                        val clean = textDraft.trim()
                        if (clean.isNotEmpty()) {
                            textDraft = ""
                            onSendMessage(clean, false)
                        }
                    },
                    shape = CircleShape,
                    color = if (textDraft.isNotBlank()) AtlasPrimary else AtlasSurfaceHigh,
                    modifier = Modifier.size(48.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Enviar",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeHeroCard() {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = AtlasSurface,
        border = BorderStroke(1.dp, AtlasBorder),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = AtlasCyan,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Pronto para planejar seu dia",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = AtlasTextPrimary
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Fale naturalmente comigo. Eu anoto, sugiro horários, aviso conflitos e ajusto tudo na conversa:\n" +
                    "• \"Preciso ir na academia hoje\"\n" +
                    "• \"Coloca às 19 e 30\"\n" +
                    "• \"Lembra do Station Notes quando chegar em casa\"",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = AtlasTextSecondary
            )
        }
    }
}

@Composable
private fun ChatBubbleItem(msg: ChatMessage) {
    val isUser = msg.role == ChatRole.USER
    val hhmm = Instant.ofEpochMilli(msg.timestamp)
        .atZone(ZoneId.systemDefault())
        .format(CHAT_TIME_FMT)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 18.dp
            ),
            color = if (isUser) AtlasPrimary else AtlasSurface,
            border = if (isUser) null else BorderStroke(1.dp, AtlasBorder),
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(
                    text = msg.content,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = if (isUser) Color.White else AtlasTextPrimary
                )

                if (!msg.actionSummary.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = AtlasSurfaceHigh
                    ) {
                        Text(
                            text = "✓ ${msg.actionSummary}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = AtlasSuccess,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Text(
                    text = hhmm,
                    fontSize = 10.sp,
                    color = if (isUser) Color.White.copy(alpha = 0.7f) else AtlasTextSecondary,
                    modifier = Modifier
                        .align(Alignment.End)
                        .padding(top = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun LiveTranscriptBubble(partial: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = AtlasSurfaceHigh,
            border = BorderStroke(1.dp, AtlasAmber.copy(alpha = 0.6f))
        ) {
            Text(
                text = "$partial…",
                fontSize = 14.sp,
                color = AtlasTextPrimary,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun ThinkingBubble() {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = AtlasSurface,
        border = BorderStroke(1.dp, AtlasCyan.copy(alpha = 0.4f))
    ) {
        Text(
            text = "Atlas analisando contexto…",
            fontSize = 13.sp,
            color = AtlasCyan,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        )
    }
}
