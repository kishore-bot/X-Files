package com.xfiles.design

import android.os.Build
import android.graphics.RenderEffect
import android.annotation.TargetApi
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

@Composable
fun rememberFrostedBackdrop(): FrostedBackdrop {
    val state = rememberHazeState()
    val enabled = !LocalReduceTransparency.current && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        LocalView.current.isHardwareAccelerated
    return remember(state, enabled) { FrostedBackdrop(state, enabled) }
}

/** Draw the source behind a sibling control so its surface can sample the live backdrop. */
class FrostedBackdrop internal constructor(private val state: HazeState, private val enabled: Boolean) {
    fun source(modifier: Modifier): Modifier =
        if (enabled) modifier.hazeSource(state) else modifier

    @Composable
    fun blur(modifier: Modifier, shape: Shape): Modifier {
        if (!enabled) return modifier
        val background = LocalEzPalette.current.background
        val style = remember(background) {
            HazeBlurStyle {
                backgroundColor(background)
                blurRadius(11.dp)
                noiseFactor(0f)
                colorEffects(emptyList())
            }
        }
        val lens = if (Build.VERSION.SDK_INT >= 33) Modifier.pillLens() else Modifier
        return modifier.clip(shape).then(lens).hazeBlur(
            input = HazeInput.Sources(state),
            style = style,
            // Blurred from a smaller copy of the list; the blur hides the difference.
            performanceMode = HazePerformanceMode.Performance,
        )
    }
}

// Keep the backdrop on its own layer. The optics must never distort icons or text.
@TargetApi(33)
@Composable
private fun Modifier.pillLens(): Modifier {
    val shader = remember { compileGlassShader(PillShader) } ?: return this
    return graphicsLayer {
        shader.setFloatUniform("bounds", size.width, size.height)
        renderEffect = RenderEffect.createRuntimeShaderEffect(shader, "source").asComposeRenderEffect()
    }
}

private const val PillShader = """
    uniform shader source;
    uniform float2 bounds;
    half4 main(float2 point) {
        float2 halfSize = bounds * 0.5;
        float radius = min(halfSize.x, halfSize.y);
        float2 axis = halfSize - radius;
        float2 p = point - halfSize;
        float2 delta = p - clamp(p, -axis, axis);
        float radial = length(delta);
        float rim = smoothstep(0.50, 1.0, radial / max(radius, 1.0));
        float2 sampleAt = point - delta * (0.24 * rim);
        return source.eval(sampleAt);
    }
"""
