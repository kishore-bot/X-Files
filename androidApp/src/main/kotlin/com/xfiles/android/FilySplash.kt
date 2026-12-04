package com.xfiles.android

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xfiles.design.FilyMascot
import com.xfiles.design.FilyMascotState
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.delay

/** The dark stage Fily was drawn for (the night splash colour); the light splash fades into it. */
private val Stage = Color(0xFF140A12)
// The first launch gets the full flight with a hover; later launches get a quick greeting with no pause.
private const val FLIGHT_FIRST_MS = 700
private const val FLIGHT_AGAIN_MS = 460
private const val HOVER_FIRST_MS = 420L
private const val EXIT_MS = 280
private const val SKIP_MS = 140
private const val SEEN_SPLASH = "seen_fily_splash"

/**
 * Puts Fily's launch flight over the app: [FilySplash] in a view of its own, removed when it ends. It goes on after
 * setContent, which would otherwise replace it. The full flight plays once; later launches get a shorter greeting.
 */
internal fun ComponentActivity.showFilySplash() {
    val prefs = getSharedPreferences("appearance", android.content.Context.MODE_PRIVATE)
    val firstTime = !prefs.getBoolean(SEEN_SPLASH, false)
    prefs.edit().putBoolean(SEEN_SPLASH, true).apply()
    val view = ComposeView(this)
    view.setContent {
        FilySplash(firstTime = firstTime, onFinished = { view.post { (view.parent as? ViewGroup)?.removeView(view) } })
    }
    addContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
}

/**
 * The launch animation after the system splash: Fily flaps in from the lower left on an arc, lands with a hop, and
 * flies up as the app appears. A tap skips it. It starts on the splash's own colour, so the hand-over is seamless.
 */
@Composable
internal fun FilySplash(firstTime: Boolean, onFinished: () -> Unit) {
    val done by rememberUpdatedState(onFinished)
    val flight = remember { Animatable(0f) }
    val exit = remember { Animatable(0f) }
    var landed by remember { mutableStateOf(false) }
    var skipped by remember { mutableStateOf(false) }
    LaunchedEffect(skipped) {
        if (!skipped) {
            flight.animateTo(1f, tween(if (firstTime) FLIGHT_FIRST_MS else FLIGHT_AGAIN_MS, easing = CubicBezierEasing(0.15f, 0.7f, 0.25f, 1f)))
            landed = true
            if (firstTime) delay(HOVER_FIRST_MS)
        }
        exit.animateTo(1f, tween(if (skipped) SKIP_MS else EXIT_MS, easing = FastOutLinearInEasing))
        done()
    }
    val window = LocalWindowInfo.current.containerSize
    val splashColor = colorResource(R.color.splash_background)
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = 1f - exit.value }
            .drawBehind { drawRect(lerp(splashColor, Stage, (flight.value * 4f).coerceAtMost(1f))) }
            .pointerInput(Unit) { detectTapGestures { skipped = true } },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            FilyMascot(
                modifier = Modifier.graphicsLayer {
                    val p = flight.value
                    val away = 1f - p
                    translationX = -away * window.width * 0.7f
                    translationY = away * window.height * 0.28f -
                        sin(PI.toFloat() * p) * window.height * 0.06f - exit.value * window.height * 0.1f
                    rotationZ = -away * 16f
                    val s = 0.4f + 0.6f * p + 0.06f * exit.value
                    scaleX = s
                    scaleY = s
                    alpha = (p * 4f).coerceAtMost(1f)
                },
                state = if (landed) FilyMascotState.Happy else FilyMascotState.Idle,
                size = 200.dp,
            )
            if (firstTime) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Xfiles",
                    color = Color.White,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.graphicsLayer { alpha = ((flight.value - 0.6f) / 0.4f).coerceIn(0f, 1f) },
                )
            }
        }
    }
}
