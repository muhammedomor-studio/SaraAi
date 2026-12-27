package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntSize
import kotlin.math.hypot

data class ThemeRevealState(
    val snapshotBitmap: Bitmap,
    val origin: Offset,
    val key: Long = System.nanoTime()
) {
    val imageBitmap: ImageBitmap = snapshotBitmap.asImageBitmap()
}

/**
 * Telegram-style circular reveal transition for Light <-> Dark theme switching.
 * Draws the previous-theme snapshot above the newly switched theme and expands a crisp
 * circular cutout hole from the exact toggle button coordinates to the farthest corner.
 */
@Composable
fun ThemeCircularRevealOverlay(
    revealState: ThemeRevealState?,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (revealState == null) return

    val progress = remember(revealState.key) { Animatable(0f) }

    LaunchedEffect(revealState.key) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = 520,
                easing = CubicBezierEasing(0.4f, 0.0f, 0.2f, 1.0f)
            )
        )
        onFinished()
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
            }
    ) {
        val originX = if (revealState.origin == Offset.Unspecified) {
            size.width * 0.88f
        } else {
            revealState.origin.x.coerceIn(0f, size.width)
        }
        val originY = if (revealState.origin == Offset.Unspecified) {
            size.height * 0.06f
        } else {
            revealState.origin.y.coerceIn(0f, size.height)
        }

        val maxRadius = maxOf(
            hypot(originX, originY),
            hypot(size.width - originX, originY),
            hypot(originX, size.height - originY),
            hypot(size.width - originX, size.height - originY)
        ) * 1.04f

        // 1. Draw captured snapshot of the previous theme
        drawImage(
            image = revealState.imageBitmap,
            dstSize = IntSize(size.width.toInt(), size.height.toInt())
        )

        // 2. Cut out expanding circle revealing the new theme underneath
        drawCircle(
            color = Color.Transparent,
            radius = maxRadius * progress.value,
            center = Offset(originX, originY),
            blendMode = BlendMode.Clear
        )
    }
}
