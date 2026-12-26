package org.mohtech.app.feature.dashboard.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.mohtech.app.core.haptics.HapticKind
import org.mohtech.app.core.haptics.LocalRaqeemHaptics
import org.mohtech.app.core.theme.RaqeemColors

fun computeVoiceButtonTargetScale(
    isPressed: Boolean,
    isRecording: Boolean
): Float = when {
    isPressed -> 0.90f
    isRecording -> 1.12f
    else -> 1.0f
}

fun clampVoiceAmplitude(amplitude: Float): Float {
    if (!amplitude.isFinite()) return 0f
    return amplitude.coerceIn(0f, 1f)
}

/**
 * VoiceRecordButton:
 * High-precision hydraulic voice input instrument.
 * Unslop & Performance Principles (Axis D2 / R5 / R6):
 * - Single-hue fintech brand color strictly: EmeraldGreen #00C48C (no multi-color neon haze).
 * - Fixed 64.dp layout box; hydraulic press compression & spring expansion execute strictly
 *   in Draw Phase via graphicsLayer to guarantee zero layout invalidation.
 * - Damped amplitude is read strictly in Draw Phase (drawBehind) to guarantee 60fps without
 *   recomposing the button every frame.
 * - Start/stop haptic feedback via RaqeemHaptics.
 */
@Composable
fun VoiceRecordButton(
    isRecording: Boolean,
    amplitude: Float,
    onRecordToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalRaqeemHaptics.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val scaleState = animateFloatAsState(
        targetValue = computeVoiceButtonTargetScale(
            isPressed = isPressed,
            isRecording = isRecording
        ),
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "micSpringScale"
    )

    val dampedAmplitudeState = animateFloatAsState(
        targetValue = if (isRecording) clampVoiceAmplitude(amplitude) else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "micDampedAmplitude"
    )

    val buttonColorState = animateColorAsState(
        targetValue = if (isRecording) RaqeemColors.CoralRose else RaqeemColors.EmeraldGreen,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "micButtonColor"
    )

    val glyphTintState = animateColorAsState(
        targetValue = if (isRecording) RaqeemColors.TextPrimary else RaqeemColors.BackgroundSlate,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "micGlyphTint"
    )

    val a11yDescription = if (isRecording) "إيقاف التسجيل الصوتي" else "بدء التسجيل الصوتي"

    Box(
        modifier = modifier
            .size(92.dp)
            .drawBehind {
                // DRAW PHASE: read damped amplitude & scale strictly here to eliminate per-frame recompositions
                val amp = dampedAmplitudeState.value
                val currentScale = scaleState.value
                val ringColor = buttonColorState.value
                val centerOffset = Offset(size.width / 2f, size.height / 2f)
                val baseRadius = 32.dp.toPx() * currentScale

                if (isRecording || amp > 0.01f) {
                    // Outer quiet wave ring 1
                    val ring1Radius = baseRadius + (14.dp.toPx() * amp)
                    drawCircle(
                        color = ringColor.copy(alpha = 0.14f + (amp * 0.20f)),
                        radius = ring1Radius,
                        center = centerOffset
                    )

                    // Outer hairline acoustic ring 2
                    val ring2Radius = baseRadius + (8.dp.toPx() * amp)
                    drawCircle(
                        color = ringColor.copy(alpha = 0.30f + (amp * 0.35f)),
                        radius = ring2Radius,
                        center = centerOffset,
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
            },
        contentAlignment = Alignment.Center
    ) {
        // Core Tactile Mic Trigger: Fixed 64.dp layout box with Draw-Phase graphicsLayer scaling
        Box(
            modifier = Modifier
                .size(64.dp)
                .graphicsLayer {
                    val s = scaleState.value
                    scaleX = s
                    scaleY = s
                }
                .clip(CircleShape)
                .background(buttonColorState.value)
                .border(
                    1.dp,
                    RaqeemColors.HairlineBorder,
                    CircleShape
                )
                .semantics {
                    role = Role.Button
                    contentDescription = a11yDescription
                }
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true, color = RaqeemColors.BackgroundSlate),
                    role = Role.Button,
                    onClick = {
                        haptics.perform(HapticKind.CONFIRM)
                        onRecordToggle()
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            MicGlyph(
                tint = glyphTintState.value,
                isRecording = isRecording
            )
        }
    }
}

@Composable
private fun MicGlyph(
    tint: Color,
    isRecording: Boolean
) {
    Canvas(modifier = Modifier.size(28.dp)) {
        val sw = 2.dp.toPx()
        val w = size.width
        val h = size.height

        if (isRecording) {
            // Active recording state: crisp rounded stop square inside subtle concentric ring
            drawCircle(
                color = tint.copy(alpha = 0.25f),
                radius = w * 0.44f,
                center = Offset(w * 0.5f, h * 0.5f),
                style = Stroke(width = 1.5.dp.toPx())
            )
            drawRoundRect(
                color = tint,
                topLeft = Offset(w * 0.29f, h * 0.29f),
                size = Size(w * 0.42f, h * 0.42f),
                cornerRadius = CornerRadius(w * 0.10f, w * 0.10f)
            )
        } else {
            // Top capsule (microphone head)
            drawRoundRect(
                color = tint,
                topLeft = Offset(w * 0.35f, h * 0.16f),
                size = Size(w * 0.30f, h * 0.44f),
                cornerRadius = CornerRadius(w * 0.15f, w * 0.15f)
            )

            // Bottom cradle arc
            drawArc(
                color = tint,
                startAngle = 0f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(w * 0.24f, h * 0.32f),
                size = Size(w * 0.52f, h * 0.36f),
                style = Stroke(width = sw, cap = StrokeCap.Round)
            )

            // Vertical stem
            drawLine(
                color = tint,
                start = Offset(w * 0.5f, h * 0.68f),
                end = Offset(w * 0.5f, h * 0.84f),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )

            // Base foot
            drawLine(
                color = tint,
                start = Offset(w * 0.34f, h * 0.84f),
                end = Offset(w * 0.66f, h * 0.84f),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )
        }
    }
}
