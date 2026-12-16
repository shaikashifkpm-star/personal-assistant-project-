package com.example.ui.components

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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.VoiceOrbState
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun VoiceOrb(
    orbState: VoiceOrbState,
    rmsLevel: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val errorColor = MaterialTheme.colorScheme.error
    val surfaceElevated = MaterialTheme.colorScheme.surfaceContainerHighest

    val infiniteTransition = rememberInfiniteTransition(label = "orb_transition")
    val pulsePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_phase"
    )
    val rotationDeg by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbital_rotation"
    )

    val smoothRms by animateFloatAsState(
        targetValue = if (orbState == VoiceOrbState.LISTENING) rmsLevel.coerceIn(0.05f, 1f) else 0f,
        animationSpec = spring(stiffness = 380f, dampingRatio = 0.7f),
        label = "rms_smooth"
    )

    val activeGlowColor = when (orbState) {
        VoiceOrbState.IDLE -> primaryColor
        VoiceOrbState.LISTENING -> primaryColor
        VoiceOrbState.THINKING -> tertiaryColor
        VoiceOrbState.SPEAKING -> secondaryColor
        VoiceOrbState.ERROR -> errorColor
    }

    val contentDesc = when (orbState) {
        VoiceOrbState.LISTENING -> stringResource(R.string.stop_listening_cd)
        else -> stringResource(R.string.mic_button_cd)
    }

    Box(
        modifier = modifier.size(124.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(124.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension * 0.31f

            // Outer ambient radial halo
            val haloMultiplier = when (orbState) {
                VoiceOrbState.LISTENING -> 1.35f + smoothRms * 0.38f
                VoiceOrbState.SPEAKING -> 1.25f + pulsePhase * 0.22f
                VoiceOrbState.THINKING -> 1.28f
                else -> 1.15f + pulsePhase * 0.1f
            }
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        activeGlowColor.copy(alpha = if (orbState == VoiceOrbState.IDLE) 0.22f else 0.42f),
                        activeGlowColor.copy(alpha = 0f)
                    ),
                    center = center,
                    radius = baseRadius * haloMultiplier * 1.45f
                ),
                radius = baseRadius * haloMultiplier * 1.45f,
                center = center
            )

            // Reactive acoustic rings when listening or speaking
            if (orbState == VoiceOrbState.LISTENING || orbState == VoiceOrbState.SPEAKING) {
                val ringFactor = if (orbState == VoiceOrbState.LISTENING) smoothRms else pulsePhase
                drawCircle(
                    color = activeGlowColor.copy(alpha = 0.35f),
                    radius = baseRadius * (1.16f + ringFactor * 0.28f),
                    center = center,
                    style = Stroke(width = 2.dp.toPx())
                )
                drawCircle(
                    color = activeGlowColor.copy(alpha = 0.18f),
                    radius = baseRadius * (1.32f + ringFactor * 0.44f),
                    center = center,
                    style = Stroke(width = 1.5.dp.toPx())
                )

                // Radial equalizer ticks around core
                val barCount = 24
                for (i in 0 until barCount) {
                    val angleRad = Math.toRadians((i * (360.0 / barCount)))
                    val wave = 0.4f + 0.6f * sin(i * 1.3 + pulsePhase * Math.PI * 2).toFloat().let {
                        (it + 1f) / 2f
                    }
                    val barLen = (4.dp.toPx() + 10.dp.toPx() * ringFactor * wave)
                    val innerR = baseRadius * 1.07f
                    val outerR = innerR + barLen
                    val start = Offset(
                        center.x + (innerR * cos(angleRad)).toFloat(),
                        center.y + (innerR * sin(angleRad)).toFloat()
                    )
                    val end = Offset(
                        center.x + (outerR * cos(angleRad)).toFloat(),
                        center.y + (outerR * sin(angleRad)).toFloat()
                    )
                    drawLine(
                        color = activeGlowColor.copy(alpha = 0.72f),
                        start = start,
                        end = end,
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }

            // Thinking orbital spinner arcs
            if (orbState == VoiceOrbState.THINKING) {
                val arcRadius = baseRadius * 1.24f
                val arcRectTopLeft = Offset(center.x - arcRadius, center.y - arcRadius)
                val arcSize = Size(arcRadius * 2, arcRadius * 2)
                drawArc(
                    color = primaryColor,
                    startAngle = rotationDeg,
                    sweepAngle = 110f,
                    useCenter = false,
                    topLeft = arcRectTopLeft,
                    size = arcSize,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                )
                drawArc(
                    color = secondaryColor,
                    startAngle = rotationDeg + 180f,
                    sweepAngle = 80f,
                    useCenter = false,
                    topLeft = arcRectTopLeft,
                    size = arcSize,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        // Tactile interactive center orb button (78.dp > 48.dp minimum)
        val interactionSource = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .size(78.dp)
                .clip(CircleShape)
                .background(
                    brush = Brush.linearGradient(
                        colors = when (orbState) {
                            VoiceOrbState.LISTENING -> listOf(primaryColor, tertiaryColor)
                            VoiceOrbState.SPEAKING -> listOf(secondaryColor, primaryColor)
                            VoiceOrbState.ERROR -> listOf(errorColor, surfaceElevated)
                            else -> listOf(surfaceElevated, surfaceElevated)
                        }
                    )
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true, color = activeGlowColor),
                    onClickLabel = contentDesc,
                    onClick = onClick
                )
                .testTag("voice_orb_button"),
            contentAlignment = Alignment.Center
        ) {
            val icon = when (orbState) {
                VoiceOrbState.LISTENING -> Icons.Rounded.Stop
                VoiceOrbState.THINKING -> Icons.Rounded.GraphicEq
                VoiceOrbState.SPEAKING -> Icons.Rounded.VolumeUp
                VoiceOrbState.ERROR -> Icons.Rounded.ErrorOutline
                VoiceOrbState.IDLE -> Icons.Rounded.Mic
            }
            val iconTint = when (orbState) {
                VoiceOrbState.LISTENING, VoiceOrbState.SPEAKING -> MaterialTheme.colorScheme.onPrimary
                VoiceOrbState.ERROR -> MaterialTheme.colorScheme.onBackground
                else -> activeGlowColor
            }
            Icon(
                imageVector = icon,
                contentDescription = contentDesc,
                tint = iconTint,
                modifier = Modifier.size(32.dp)
            )
        }
    }
}
