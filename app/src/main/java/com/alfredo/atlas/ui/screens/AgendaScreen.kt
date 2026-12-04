package com.alfredo.atlas.ui.screens

import android.app.TimePickerDialog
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskStatus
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
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val AGENDA_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")

@Composable
fun AgendaScreen(
    tasks: List<Task>,
    onMarkDone: (Task) -> Unit,
    onSnooze30m: (Task) -> Unit,
    onMarkInterrupted: (Task) -> Unit,
    onSetExactTime: (Task, Int, Int) -> Unit,
    onClearFixedTime: (Task) -> Unit,
    onCycleContext: (Task) -> Unit,
    onDelete: (Task) -> Unit
) {
    val context = LocalContext.current
    val now = System.currentTimeMillis()

    val interrupted = tasks.filter { it.status == TaskStatus.INTERRUPTED }
    val timed = tasks.filter {
        it.status != TaskStatus.INTERRUPTED && it.snoozedUntil != null && it.snoozedUntil > now
    }.sortedBy { it.snoozedUntil }
    val smartWindow = tasks.filter {
        it.status != TaskStatus.INTERRUPTED && (it.snoozedUntil == null || it.snoozedUntil <= now)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Text(
            text = "Agenda Inteligente",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = AtlasTextPrimary,
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
        )
        Text(
            text = "Toque no horário de qualquer item para ajustar ou deixar em janela livre.",
            fontSize = 12.sp,
            color = AtlasTextSecondary,
            modifier = Modifier.padding(bottom = 10.dp)
        )

        if (tasks.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = AtlasSurface,
                border = BorderStroke(1.dp, AtlasBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp)
            ) {
                Text(
                    text = "Nenhuma pendência ativa. Converse com o Atlas na primeira aba para planejar o dia.",
                    fontSize = 14.sp,
                    color = AtlasTextSecondary,
                    modifier = Modifier.padding(20.dp)
                )
            }
            return
        }

        LazyColumn(
            contentPadding = PaddingValues(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            if (interrupted.isNotEmpty()) {
                item {
                    SectionLabel("Retomada Prioritária (${interrupted.size})", AtlasAmber)
                }
                items(interrupted, key = { it.id }) { task ->
                    AgendaTaskCard(
                        task = task,
                        nowMillis = now,
                        onPickTime = { openTimePicker(context, task, now, onSetExactTime) },
                        onClearTime = { onClearFixedTime(task) },
                        onCycleContext = { onCycleContext(task) },
                        onDone = { onMarkDone(task) },
                        onSnooze30m = { onSnooze30m(task) },
                        onInterrupt = { onMarkInterrupted(task) },
                        onDelete = { onDelete(task) }
                    )
                }
            }

            if (timed.isNotEmpty()) {
                item {
                    SectionLabel("Com Horário Marcado (${timed.size})", AtlasCyan)
                }
                items(timed, key = { it.id }) { task ->
                    AgendaTaskCard(
                        task = task,
                        nowMillis = now,
                        onPickTime = { openTimePicker(context, task, now, onSetExactTime) },
                        onClearTime = { onClearFixedTime(task) },
                        onCycleContext = { onCycleContext(task) },
                        onDone = { onMarkDone(task) },
                        onSnooze30m = { onSnooze30m(task) },
                        onInterrupt = { onMarkInterrupted(task) },
                        onDelete = { onDelete(task) }
                    )
                }
            }

            if (smartWindow.isNotEmpty()) {
                item {
                    SectionLabel("Janela Inteligente • Sem Hora Fixa (${smartWindow.size})", AtlasPrimary)
                }
                items(smartWindow, key = { it.id }) { task ->
                    AgendaTaskCard(
                        task = task,
                        nowMillis = now,
                        onPickTime = { openTimePicker(context, task, now, onSetExactTime) },
                        onClearTime = { onClearFixedTime(task) },
                        onCycleContext = { onCycleContext(task) },
                        onDone = { onMarkDone(task) },
                        onSnooze30m = { onSnooze30m(task) },
                        onInterrupt = { onMarkInterrupted(task) },
                        onDelete = { onDelete(task) }
                    )
                }
            }
        }
    }
}

private fun openTimePicker(
    context: android.content.Context,
    task: Task,
    nowMillis: Long,
    onPicked: (Task, Int, Int) -> Unit
) {
    val baseInstant = task.snoozedUntil?.takeIf { it > nowMillis } ?: (nowMillis + 3_600_000L)
    val zoned = Instant.ofEpochMilli(baseInstant).atZone(ZoneId.systemDefault())
    TimePickerDialog(
        context,
        { _, hourOfDay, minute -> onPicked(task, hourOfDay, minute) },
        zoned.hour,
        zoned.minute,
        true
    ).show()
}

@Composable
private fun SectionLabel(title: String, color: androidx.compose.ui.graphics.Color) {
    Text(
        text = title,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        color = color,
        modifier = Modifier.padding(top = 6.dp)
    )
}

@Composable
private fun AgendaTaskCard(
    task: Task,
    nowMillis: Long,
    onPickTime: () -> Unit,
    onClearTime: () -> Unit,
    onCycleContext: () -> Unit,
    onDone: () -> Unit,
    onSnooze30m: () -> Unit,
    onInterrupt: () -> Unit,
    onDelete: () -> Unit
) {
    val hasFutureAlarm = task.snoozedUntil != null && task.snoozedUntil > nowMillis
    val borderColor = if (task.status == TaskStatus.INTERRUPTED) AtlasAmber else AtlasBorder

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = AtlasSurface,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = task.title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = AtlasTextPrimary
            )

            if (!task.nudgeText.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = task.nudgeText,
                    fontSize = 12.sp,
                    color = AtlasTextSecondary
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AssistChip(
                    onClick = onPickTime,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.AccessTime,
                            contentDescription = null,
                            tint = if (hasFutureAlarm) AtlasCyan else AtlasTextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = {
                        val text = if (hasFutureAlarm) {
                            Instant.ofEpochMilli(task.snoozedUntil!!)
                                .atZone(ZoneId.systemDefault())
                                .format(AGENDA_TIME_FMT)
                        } else {
                            "Definir hora"
                        }
                        Text(text, fontSize = 12.sp)
                    },
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = AtlasSurfaceHigh,
                        labelColor = if (hasFutureAlarm) AtlasCyan else AtlasTextPrimary
                    ),
                    border = null
                )

                AssistChip(
                    onClick = onCycleContext,
                    label = {
                        Text(contextLabelPt(task.contextTag), fontSize = 12.sp)
                    },
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = AtlasSurfaceHigh,
                        labelColor = AtlasTextPrimary
                    ),
                    border = null
                )

                if (hasFutureAlarm) {
                    TextButton(
                        onClick = onClearTime,
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Text("Deixar livre", fontSize = 11.sp, color = AtlasTextSecondary)
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            ) {
                TextButton(onClick = onDone) {
                    Icon(Icons.Rounded.CheckCircle, null, tint = AtlasSuccess, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Feito", color = AtlasSuccess, fontSize = 12.sp)
                }

                TextButton(onClick = onSnooze30m) {
                    Icon(Icons.Rounded.Schedule, null, tint = AtlasTextPrimary, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("+30m", color = AtlasTextPrimary, fontSize = 12.sp)
                }

                TextButton(onClick = onInterrupt) {
                    Icon(Icons.Rounded.PauseCircleOutline, null, tint = AtlasAmber, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Pausar", color = AtlasAmber, fontSize = 12.sp)
                }

                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.DeleteOutline, "Excluir", tint = AtlasDanger, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

private fun contextLabelPt(tag: ContextTag): String = when (tag) {
    ContextTag.HOME -> "Contexto: Casa"
    ContextTag.PC -> "Contexto: PC"
    ContextTag.OUTSIDE -> "Contexto: Rua"
    ContextTag.QUICK -> "Contexto: Rápido"
    ContextTag.ANY -> "Contexto: Livre"
}
