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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@Composable
fun SaraVoiceOrb(
    voiceState: VoiceState,
    audioLevel: Float,
    contentDescriptionText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "orb_transition")

    val wavePhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (voiceState) {
                    VoiceState.SPEAKING -> 950
                    VoiceState.LISTENING -> 1150
                    VoiceState.THINKING -> 1400
                    else -> 2800
                },
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave_phase"
    )

    val pulseProgress by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (voiceState) {
                    VoiceState.LISTENING -> 1100
                    VoiceState.SPEAKING -> 880
                    VoiceState.THINKING -> 1500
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
                durationMillis = if (voiceState == VoiceState.THINKING) 1500 else 6500,
                easing = LinearEasing
            )
        ),
        label = "rotation"
    )

    val smoothLevel by animateFloatAsState(
        targetValue = when (voiceState) {
            VoiceState.LISTENING -> audioLevel.coerceIn(0.12f, 1f)
            VoiceState.SPEAKING -> 0.85f
            VoiceState.THINKING -> 0.35f
            else -> 0f
        },
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 360f),
        label = "smooth_level"
    )

    val orbScale by animateFloatAsState(
        targetValue = when (voiceState) {
            VoiceState.LISTENING -> 1.03f + smoothLevel * 0.08f
            VoiceState.SPEAKING -> 1.05f + 0.03f * sin(wavePhase)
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

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.semantics { contentDescription = contentDescriptionText }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(168.dp)
        ) {
            Canvas(modifier = Modifier.size(168.dp)) {
                val baseRadius = size.minDimension * 0.34f
                val maxWaveOffset = size.minDimension * (0.13f + smoothLevel * 0.09f)

                val waveAlpha = (1f - pulseProgress) * when (voiceState) {
                    VoiceState.IDLE -> 0.2f
                    VoiceState.LISTENING -> 0.5f + smoothLevel * 0.25f
                    VoiceState.SPEAKING -> 0.58f
                    VoiceState.THINKING -> 0.36f
                    VoiceState.ERROR -> 0.35f
                }

                drawCircle(
                    color = accentColor.copy(alpha = waveAlpha),
                    radius = baseRadius + maxWaveOffset * pulseProgress
                )

                if (voiceState == VoiceState.LISTENING || voiceState == VoiceState.SPEAKING) {
                    val secondProgress = (pulseProgress + 0.5f) % 1f
                    drawCircle(
                        color = SpectrumMagenta.copy(alpha = (1f - secondProgress) * 0.34f),
                        radius = baseRadius + maxWaveOffset * secondProgress
                    )
                }

                // Spectrum gradient halo ring
                drawCircle(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            SpectrumCyan,
                            SpectrumMint,
                            SpectrumAmber,
                            SpectrumMagenta,
                            SpectrumCyan
                        )
                    ),
                    radius = baseRadius + 9.dp.toPx() + (smoothLevel * 4.dp.toPx()),
                    style = Stroke(
                        width = (if (voiceState == VoiceState.SPEAKING) 4.2.dp else 3.dp).toPx(),
                        cap = StrokeCap.Round
                    ),
                    alpha = if (voiceState == VoiceState.IDLE) 0.45f else 0.96f
                )

                if (voiceState == VoiceState.THINKING || voiceState == VoiceState.SPEAKING) {
                    drawArc(
                        color = if (voiceState == VoiceState.SPEAKING) SpectrumMint else accentColor,
                        startAngle = sweepRotation,
                        sweepAngle = if (voiceState == VoiceState.SPEAKING) 110f else 82f,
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
                        elevation = if (voiceState == VoiceState.IDLE) 12.dp else 20.dp,
                        shape = CircleShape,
                        ambientColor = accentColor.copy(alpha = 0.4f),
                        spotColor = accentColor.copy(alpha = 0.5f)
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

        // Live Talking & Listening Equalizer Soundwave Strip
        if (voiceState == VoiceState.LISTENING || voiceState == VoiceState.SPEAKING || voiceState == VoiceState.THINKING) {
            Spacer(modifier = Modifier.height(6.dp))
            SaraSoundwaveBars(
                voiceState = voiceState,
                wavePhase = wavePhase,
                amplitude = smoothLevel
            )
        }
    }
}

@Composable
private fun SaraSoundwaveBars(
    voiceState: VoiceState,
    wavePhase: Float,
    amplitude: Float
) {
    val barColors = remember {
        listOf(
            SpectrumCyan,
            SpectrumMint,
            SpectrumCyan,
            SpectrumMint,
            SpectrumAmber,
            SpectrumMagenta,
            SpectrumAmber,
            SpectrumMint,
            SpectrumCyan
        )
    }

    Canvas(
        modifier = Modifier
            .width(136.dp)
            .height(28.dp)
    ) {
        val count = barColors.size
        val barWidth = 6.dp.toPx()
        val gap = (size.width - count * barWidth) / (count - 1).coerceAtLeast(1)
        val centerIdx = (count - 1) / 2f

        for (i in 0 until count) {
            val distNorm = 1f - (abs(i - centerIdx) / centerIdx).coerceIn(0f, 1f)
            val env = 0.35f + 0.65f * distNorm
            val oscillation = when (voiceState) {
                VoiceState.SPEAKING -> 0.4f + 0.6f * abs(sin(wavePhase + i * 0.72f))
                VoiceState.LISTENING -> 0.25f + 0.75f * abs(sin(wavePhase * 1.1f + i * 0.85f))
                VoiceState.THINKING -> 0.25f + 0.45f * abs(sin(wavePhase * 0.8f + i * 0.6f))
                else -> 0.15f
            }
            val heightPx = (size.height * (0.22f + 0.78f * oscillation * env * amplitude.coerceAtLeast(0.28f)))
                .coerceIn(4.dp.toPx(), size.height)
            val x = i * (barWidth + gap)
            val y = (size.height - heightPx) / 2f

            drawRoundRect(
                color = barColors[i],
                topLeft = Offset(x, y),
                size = Size(barWidth, heightPx),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}
