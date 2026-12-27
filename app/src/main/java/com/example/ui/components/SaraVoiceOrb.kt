package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.VoiceState
import com.example.ui.theme.SpectrumAmber
import com.example.ui.theme.SpectrumCyan
import com.example.ui.theme.SpectrumMagenta
import com.example.ui.theme.SpectrumMint

@Composable
fun SaraVoiceOrb(
    voiceState: VoiceState,
    contentDescriptionText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "orb_transition")

    val pulseProgress by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (voiceState) {
                    VoiceState.LISTENING -> 1250
                    VoiceState.SPEAKING -> 950
                    VoiceState.THINKING -> 1600
                    else -> 2800
                },
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse"
    )

    val sweepRotation by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (voiceState == VoiceState.THINKING) 1800 else 7500,
                easing = LinearEasing
            )
        ),
        label = "rotation"
    )

    val orbScale by animateFloatAsState(
        targetValue = when (voiceState) {
            VoiceState.LISTENING -> 1.07f
            VoiceState.SPEAKING -> 1.05f
            VoiceState.THINKING -> 0.98f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 260f),
        label = "orb_scale"
    )

    val accentColor by animateColorAsState(
        targetValue = when (voiceState) {
            VoiceState.LISTENING -> SpectrumCyan
            VoiceState.THINKING -> SpectrumAmber
            VoiceState.SPEAKING -> SpectrumMint
            VoiceState.ERROR -> MaterialTheme.colorScheme.error
            VoiceState.IDLE -> MaterialTheme.colorScheme.primary
        },
        label = "accent_color"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(168.dp)
            .semantics { contentDescription = contentDescriptionText }
    ) {
        // Outer concentric pulse waves + sweeping spectrum arc
        Canvas(modifier = Modifier.size(168.dp)) {
            val baseRadius = size.minDimension * 0.34f
            val maxWaveOffset = size.minDimension * 0.16f

            val waveAlpha = (1f - pulseProgress) * when (voiceState) {
                VoiceState.IDLE -> 0.22f
                VoiceState.LISTENING -> 0.55f
                VoiceState.SPEAKING -> 0.48f
                VoiceState.THINKING -> 0.38f
                VoiceState.ERROR -> 0.35f
            }

            drawCircle(
                color = accentColor.copy(alpha = waveAlpha),
                radius = baseRadius + maxWaveOffset * pulseProgress
            )

            if (voiceState == VoiceState.LISTENING || voiceState == VoiceState.SPEAKING) {
                val secondProgress = (pulseProgress + 0.5f) % 1f
                drawCircle(
                    color = SpectrumMagenta.copy(alpha = (1f - secondProgress) * 0.26f),
                    radius = baseRadius + maxWaveOffset * secondProgress
                )
            }

            // Crisp halo ring
            drawCircle(
                brush = Brush.sweepGradient(
                    colors = listOf(
                        accentColor,
                        SpectrumMint,
                        SpectrumAmber,
                        SpectrumMagenta,
                        accentColor
                    )
                ),
                radius = baseRadius + 9.dp.toPx(),
                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                alpha = if (voiceState == VoiceState.IDLE) 0.45f else 0.92f
            )

            if (voiceState == VoiceState.THINKING) {
                drawArc(
                    color = accentColor,
                    startAngle = sweepRotation,
                    sweepAngle = 82f,
                    useCenter = false,
                    style = Stroke(width = 4.5.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        // Core circular lens displaying user's provided Sara logo
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(112.dp)
                .scale(orbScale)
                .shadow(
                    elevation = if (voiceState == VoiceState.IDLE) 12.dp else 18.dp,
                    shape = CircleShape,
                    ambientColor = accentColor.copy(alpha = 0.35f),
                    spotColor = accentColor.copy(alpha = 0.45f)
                )
                .clip(CircleShape)
                .background(Color.Black)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.3f)),
                    onClick = onClick
                )
                .testTag("sara_voice_orb")
        ) {
            Image(
                painter = painterResource(id = R.drawable.sara_logo),
                contentDescription = contentDescriptionText,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(112.dp)
                    .clip(CircleShape)
            )
        }
    }
}
