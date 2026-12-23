package com.xfiles.design

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/** What Fily is doing. The assistant maps its own state onto these; Happy is for a moment of success. */
enum class FilyMascotState { Idle, Listening, Thinking, Speaking, Happy }

/**
 * Fily's colour orb with a soft halo. It breathes when idle, sends out rings while listening, is circled by dots
 * while thinking and pulses while speaking. Animation runs through draw and layer reads only, so a frame never
 * recomposes. With Remove animations on ([LocalReducedMotion]) the orb stands still.
 */
@Composable
fun FilyMascot(
    modifier: Modifier = Modifier,
    state: FilyMascotState = FilyMascotState.Idle,
    size: Dp = 190.dp,
) {
    val reduced = LocalReducedMotion.current
    val clock = if (reduced) remember { stillClock() } else rememberLiveClock()
    val spec: AnimationSpec<Float> = if (reduced) snap<Float>() else spring<Float>(dampingRatio = 0.8f, stiffness = 260f)
    val listen = animateFloatAsState(if (state == FilyMascotState.Listening) 1f else 0f, spec, label = "listen")
    val think = animateFloatAsState(if (state == FilyMascotState.Thinking) 1f else 0f, spec, label = "think")
    val speak = animateFloatAsState(if (state == FilyMascotState.Speaking) 1f else 0f, spec, label = "speak")
    val happy = animateFloatAsState(if (state == FilyMascotState.Happy) 1f else 0f, spec, label = "happy")
    Box(
        modifier.size(size).drawWithCache {
            val radius = (this.size.minDimension / 2f).coerceAtLeast(1f)
            val halo = Brush.radialGradient(
                0f to HaloBlue.copy(alpha = 0.5f), 0.6f to HaloViolet.copy(alpha = 0.26f), 1f to Color.Transparent,
                radius = radius,
            )
            val ring = Stroke(1.5.dp.toPx())
            onDrawBehind {
                drawCircle(halo, radius, alpha = 0.7f + 0.3f * clock.breath.value)
                if (listen.value > 0f) drawRings(radius, clock.wave.value, listen.value, ring)
                if (think.value > 0f) drawOrbit(radius, clock.orbit.value, think.value)
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(size * ORB_SHARE)
                .graphicsLayer {
                    val scale = 1f + 0.03f * clock.breath.value + 0.09f * clock.voice.value * speak.value + 0.08f * happy.value
                    scaleX = scale
                    scaleY = scale
                }
                .filyOrb(),
        )
    }
}

/** The Fily prompt for an empty search: orb, title, subtitle and the "Ask Fily" pill. */
@Composable
fun FilyMascotCallToAction(onAsk: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FilyMascot(size = 160.dp)
        Text(
            "AI assistant Fily is here!",
            style = MaterialTheme.typography.titleMedium.copy(
                shadow = Shadow(color = Color(0xFF38E8FF).copy(alpha = 0.55f), blurRadius = 16f),
            ),
            color = Color(0xFF93C5FD),
            textAlign = TextAlign.Center,
        )
        Text(
            "No matching files? Let me help you find it.",
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.78f),
            textAlign = TextAlign.Center,
        )
        FilyStatusPill(
            text = "Ask Fily · speak now",
            modifier = Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onAsk),
        )
    }
}

/** The dark glass status pill from the HTML overlay, with a pulsing red dot. */
@Composable
fun FilyStatusPill(text: String, modifier: Modifier = Modifier) {
    val dot = if (LocalReducedMotion.current) null else {
        rememberInfiniteTransition(label = "fily-pill").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "pill-dot",
        )
    }
    Row(
        modifier
            .clip(CircleShape)
            .background(PillGlass, CircleShape)
            .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Spacer(Modifier.size(8.dp).drawBehind { drawCircle(PinkRed, alpha = 0.55f + 0.45f * (dot?.value ?: 1f)) })
        Text(text, style = MaterialTheme.typography.labelLarge, color = Color.White)
    }
}

private const val ORB_SHARE = 0.62f
private const val TWO_PI = 6.2831855f
private val HaloBlue = Color(0xFF2F7BFF)
private val HaloViolet = Color(0xFF7A4DFF)
private val RingBlue = Color(0xFF7FE9FF)
private val DotPink = Color(0xFFE79BFF)
private val PillGlass = Color(0xBF1C1018)
private val PinkRed = Color(0xFFF43F5E)

/** Looping phases from 0 to 1, read only while drawing. */
private class OrbClock(val breath: State<Float>, val wave: State<Float>, val orbit: State<Float>, val voice: State<Float>)

private fun stillClock(): OrbClock {
    fun still(value: Float): State<Float> = mutableFloatStateOf(value)
    return OrbClock(breath = still(0.5f), wave = still(0.4f), orbit = still(0f), voice = still(0f))
}

@Composable
private fun rememberLiveClock(): OrbClock {
    val t = rememberInfiniteTransition(label = "fily")
    return OrbClock(
        breath = t.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath"),
        wave = t.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart), label = "wave"),
        orbit = t.animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart), label = "orbit"),
        voice = t.animateFloat(0f, 1f, infiniteRepeatable(tween(330, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "voice"),
    )
}

private fun DrawScope.drawRings(radius: Float, wave: Float, listen: Float, stroke: Stroke) {
    for (index in 0 until 2) {
        val phase = (wave + index / 2f) % 1f
        drawCircle(RingBlue, radius * (ORB_SHARE + (0.98f - ORB_SHARE) * phase), alpha = listen * (1f - phase), style = stroke)
    }
}

private fun DrawScope.drawOrbit(radius: Float, orbit: Float, think: Float) {
    for (index in 0 until 3) {
        val angle = TWO_PI * (orbit + index / 3f)
        val at = center + Offset(cos(angle), sin(angle)) * (radius * 0.82f)
        drawCircle(DotPink, radius * 0.06f, at, alpha = think)
    }
}
