package com.alfredo.atlas.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.alfredo.atlas.ui.theme.AtlasAmber
import com.alfredo.atlas.ui.theme.AtlasCyan
import com.alfredo.atlas.ui.theme.AtlasDanger
import com.alfredo.atlas.ui.theme.AtlasPrimary

@Composable
fun AtlasVoiceOrb(
    isListening: Boolean,
    isSpeaking: Boolean,
    isProcessing: Boolean,
    rmsLevel: Float,
    size: Dp = 92.dp,
    onClick: () -> Unit
) {
    val infinite = rememberInfiniteTransition(label = "orb_breath")
    val breath by infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breath_scale"
    )

    val liveBoost by animateFloatAsState(
        targetValue = when {
            isListening -> 1.0f + (rmsLevel.coerceIn(0f, 1f) * 0.36f)
            isSpeaking -> 1.16f
            isProcessing -> 1.08f
            else -> 1.0f
        },
        animationSpec = tween(durationMillis = 120),
        label = "rms_boost"
    )

    val coreColor = when {
        isListening -> AtlasDanger
        isSpeaking -> AtlasCyan
        isProcessing -> AtlasAmber
        else -> AtlasPrimary
    }

    val secondaryColor = when {
        isListening -> Color(0xFFFB923C)
        isSpeaking -> AtlasPrimary
        isProcessing -> Color(0xFFFBBF24)
        else -> AtlasCyan
    }

    Box(
        modifier = Modifier
            .size(size * 1.38f)
            .clip(CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val centerRadius = (size.toPx() / 2f)
            val outerWave = centerRadius * breath * liveBoost

            drawCircle(
                color = coreColor.copy(alpha = if (isListening || isSpeaking) 0.22f else 0.10f),
                radius = outerWave * 1.18f
            )
            drawCircle(
                color = secondaryColor.copy(alpha = 0.28f),
                radius = outerWave * 1.04f,
                style = Stroke(width = 2.5.dp.toPx())
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(secondaryColor, coreColor)
                ),
                radius = centerRadius * (if (isListening) 1.04f else 0.96f)
            )
        }

        val icon = when {
            isListening -> Icons.Rounded.Stop
            isSpeaking -> Icons.Rounded.GraphicEq
            isProcessing -> Icons.Rounded.HourglassTop
            else -> Icons.Rounded.Mic
        }

        Icon(
            imageVector = icon,
            contentDescription = "Falar com Atlas",
            tint = Color.White,
            modifier = Modifier.size(size * 0.44f)
        )
    }
}
