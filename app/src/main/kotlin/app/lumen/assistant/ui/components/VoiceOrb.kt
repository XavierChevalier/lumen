package app.lumen.assistant.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lumen.assistant.ui.Phase
import app.lumen.assistant.ui.theme.LumenPalette
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Three additive light blobs orbiting a bright core. Listening: radius follows the mic level.
 * Thinking: fast orbit. Speaking: soft pulse. Idle: slow breathing. All transitions are springs.
 */
@Composable
fun VoiceOrb(phase: Phase, level: Float, size: Dp = 76.dp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val palette = when (phase) {
        Phase.LISTENING -> LumenPalette.Listening
        Phase.THINKING -> LumenPalette.Thinking
        Phase.SPEAKING -> LumenPalette.Speaking
        Phase.IDLE -> LumenPalette.Idle
    }
    val c0 by animateColorAsState(palette[0], tween(600), label = "c0")
    val c1 by animateColorAsState(palette[1], tween(600), label = "c1")
    val c2 by animateColorAsState(palette[2], tween(600), label = "c2")

    // Angle integrated per frame so speed changes (idle ↔ thinking) never jump.
    val speed by animateFloatAsState(if (phase == Phase.THINKING) 240f else 40f, tween(600), label = "speed")
    var spin by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                spin = (spin + speed * (now - last) / 1_000_000_000f) % 360f
                last = now
            }
        }
    }

    val infinite = rememberInfiniteTransition(label = "orb")
    val breathe by infinite.animateFloat(
        0f,
        1f,
        infiniteRepeatable(tween(if (phase == Phase.SPEAKING) 700 else 2200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "breathe",
    )
    val voice by animateFloatAsState(
        if (phase == Phase.LISTENING) level else 0f,
        spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMedium),
        label = "voice",
    )
    val pulse = when (phase) {
        Phase.SPEAKING -> 0.10f
        Phase.IDLE -> 0.04f
        else -> 0.02f
    }
    val pressed = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current

    Canvas(
        modifier
            .size(size)
            .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
            .semantics { contentDescription = "Assistant, ${phase.name.lowercase()}" }
            .clickable(interactionSource = pressed, indication = null, role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            },
    ) {
        val rBase = this.size.minDimension / 2f
        val core = rBase * (0.46f + 0.22f * voice + pulse * breathe)
        listOf(c0, c1, c2).forEachIndexed { i, color ->
            val angle = ((spin * (1f + i * 0.33f)) + i * 120f) * (PI / 180f).toFloat()
            val orbit = core * (0.30f + 0.25f * voice)
            val center = Offset(this.center.x + cos(angle) * orbit, this.center.y + sin(angle) * orbit)
            val r = core * 1.05f
            drawCircle(
                brush = Brush.radialGradient(listOf(color.copy(alpha = 0.9f), color.copy(alpha = 0f)), center, r),
                radius = r,
                center = center,
                blendMode = BlendMode.Plus,
            )
        }
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color.White.copy(alpha = 0.95f), c0.copy(alpha = 0.35f), Color.Transparent),
                this.center,
                core * 0.62f,
            ),
            radius = core * 0.62f,
        )
    }
}
