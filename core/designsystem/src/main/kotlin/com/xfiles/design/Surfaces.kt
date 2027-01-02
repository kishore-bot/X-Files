package com.xfiles.design

import android.annotation.TargetApi
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.platform.LocalView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

val LocalReduceTransparency = staticCompositionLocalOf { false }

// Shared tint and edge treatments. Screens that overlap scrolling content can add a
// FrostedBackdrop beneath selected controls; ordinary rows and cards use these fills alone.

/**
 * Frosted-glass surface. [strength] 0..1 moves from subtle to nearly opaque.
 * Content is clipped to [shape].
 */
@Composable
fun Modifier.glass(shape: Shape, strength: Float = 0.45f): Modifier {
    val palette = LocalEzPalette.current
    val solid = LocalReduceTransparency.current
    return this.then(remember(palette, shape, strength, solid) { glassLayers(palette, shape, strength, solid) })
}

/** The glass of every top and bottom bar, with a soft shadow, so they all read as one family. */
@Composable
fun Modifier.glassBar(shape: Shape = EzShapes.Bar, strength: Float = 0.45f): Modifier {
    val palette = LocalEzPalette.current
    val solid = LocalReduceTransparency.current
    return this.then(
        remember(palette, shape, strength, solid) {
            Modifier.chromeShadow(shape, palette.glassShadow, 3.dp)
                .then(glassLayers(palette, shape, strength, solid))
        },
    )
}

/** Detached controls: a low elevation shadow, with the same readable glass tint. */
@Composable
fun Modifier.floatingGlass(shape: Shape = EzShapes.Pill, strength: Float = 0.55f): Modifier {
    val palette = LocalEzPalette.current
    val solid = LocalReduceTransparency.current
    return this.then(
        remember(palette, shape, strength, solid) {
            Modifier.chromeShadow(shape, palette.glassShadow, 4.dp)
                .then(glassLayers(palette, shape, strength, solid))
        },
    )
}

/** A glass row or card in a list: a lighter shadow than a bar. */
@Composable
fun Modifier.glassCard(shape: Shape = EzShapes.Card, strength: Float = 0.5f): Modifier {
    val palette = LocalEzPalette.current
    val solid = LocalReduceTransparency.current
    return this.then(
        remember(palette, shape, strength, solid) {
            Modifier.chromeShadow(shape, palette.glassShadow, 2.dp)
                .then(glassLayers(palette, shape, strength, solid))
        },
    )
}

/** A chosen chip or card: the same glass with a blue tint and outline. Its icons and text use [EzColors.Accent]. */
@Composable
fun Modifier.glassSelected(shape: Shape = EzShapes.Card): Modifier {
    val accent = EzColors.Accent
    return glassCard(shape, 0.75f)
        .background(accent.copy(alpha = 0.16f), shape)
        .border(1.5.dp, accent, shape)
}

/**
 * The panel of a dialog, sheet, drawer or floating card: nearly opaque, with
 * a faint wash towards the bottom, a bright edge and a soft shadow, so it
 * reads as frosted glass over the dimmed screen and its text keeps AA contrast.
 */
@Composable
fun Modifier.glassPanel(shape: Shape, elevation: Dp = 18.dp): Modifier {
    val palette = LocalEzPalette.current
    val solid = LocalReduceTransparency.current
    return this.then(
        remember(palette, shape, elevation, solid) {
            val fill = Brush.verticalGradient(listOf(palette.dialogSurface, palette.sheetSurface.copy(alpha = if (solid) 1f else 0.985f)))
            Modifier
                .raised(shape, elevation, palette.glassShadow)
                .background(fill, shape)
                .background(glowBrush(palette), shape)
                .background(reflectionBrush(palette), shape)
                .border(1.dp, edgeBrush(palette), shape)
                .clip(shape)
        },
    )
}

/** Video is independent of app theme: a clear smoky glass that keeps white controls legible over bright frames. */
@Composable
fun Modifier.mediaGlass(shape: Shape): Modifier {
    val solid = LocalReduceTransparency.current
    return then(
        remember(shape, solid) {
            Modifier.clip(shape)
                .background(if (solid) MediaSmoke else MediaSmoke.copy(alpha = 0.52f))
                .background(MediaSheen)
                .border(1.dp, MediaEdge, shape)
        },
    )
}

private val MediaSmoke = Color(0xFF20262E)
private val MediaSheen = Brush.verticalGradient(
    0f to Color.White.copy(alpha = 0.16f), 0.45f to Color.White.copy(alpha = 0.03f), 1f to Color.White.copy(alpha = 0.09f),
)
private val MediaEdge = Brush.linearGradient(
    0f to Color.White.copy(alpha = 0.60f), 0.45f to Color.White.copy(alpha = 0.16f), 1f to Color.White.copy(alpha = 0.46f),
)

private fun glassLayers(palette: EzPalette, shape: Shape, strength: Float, solid: Boolean): Modifier {
    if (solid) return Modifier.clip(shape).background(palette.dialogSurface).border(1.dp, palette.hairline, shape)
    val alpha = palette.glassAlpha(strength)
    val fill = Brush.verticalGradient(
        0f to palette.glassTop.copy(alpha = alpha),
        0.53f to palette.glassTop.copy(alpha = alpha * (0.54f + 0.46f * alpha)),
        1f to palette.glassBottom.copy(alpha = alpha),
    )
    return Modifier.clip(shape)
        .background(fill)
        .background(glowBrush(palette))
        .background(reflectionBrush(palette))
        .border(1.dp, edgeBrush(palette), shape)
}

private fun glowBrush(palette: EzPalette) = Brush.verticalGradient(
    0f to palette.glassGlow, 0.16f to Color.Transparent,
    0.84f to Color.Transparent, 1f to palette.glassGlow,
)

private fun reflectionBrush(palette: EzPalette) = Brush.linearGradient(
    0f to palette.glassGlow,
    0.28f to Color.Transparent,
    0.82f to Color.Transparent,
    1f to palette.glassGlow,
)

private fun edgeBrush(palette: EzPalette) = Brush.linearGradient(
    0f to palette.glassEdgeTop, 0.39f to palette.glassEdgeBottom,
    0.68f to palette.glassEdgeBottom, 1f to palette.glassEdgeTop,
)

/** A low platform shadow instead of expanded filled outlines that form visible rings on paper. */
private fun Modifier.chromeShadow(shape: Shape, color: Color, elevation: Dp): Modifier = shadow(
    elevation = elevation,
    shape = shape,
    clip = false,
    ambientColor = color.copy(alpha = 0.14f),
    spotColor = color.copy(alpha = 0.2f),
)

/** Solid surface with a soft drop shadow: document pages, the primary button, panels. */
fun Modifier.raised(shape: Shape, elevation: Dp = 10.dp, tint: Color = ShadowInk): Modifier =
    shadow(elevation, shape, ambientColor = tint.copy(alpha = 0.18f), spotColor = tint.copy(alpha = 0.22f))

private val ShadowInk = Color(0xFF162949)

/** The brand's blue gradient (active chip, primary button). */
val PrimaryGradient = Brush.linearGradient(listOf(Color(0xFF1279FF), Color(0xFF005FE8), Color(0xFF004AC7)))

/** The gloss on blue: a bright upper half that fades out, like the mockup's buttons. */
private val PrimaryGloss = Brush.verticalGradient(
    0f to Color.White.copy(alpha = 0.22f),
    0.25f to Color.White.copy(alpha = 0.04f),
    0.5f to Color.Transparent,
)
private val PrimaryEdge = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.05f)))

/** Glossy blue: the primary button, the selected chip. Same in both themes. */
fun Modifier.glossyPrimary(shape: Shape, elevation: Dp = 12.dp): Modifier = this
    .raised(shape, elevation, EzColors.Primary)
    .background(PrimaryGradient, shape)
    .background(PrimaryGloss, shape)
    .border(1.dp, PrimaryEdge, shape)
    .clip(shape)

/**
 * Expressive spring feedback: shrinks slightly while pressed. The scale is
 * read inside the layer block, so pressing only redraws; it never recomposes.
 */
@Composable
fun Modifier.pressScale(interaction: MutableInteractionSource, pressedScale: Float = 0.96f): Modifier {
    val reduced = LocalReducedMotion.current
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed && !reduced) pressedScale else 1f,
        animationSpec = if (reduced) snap() else EzMotion.interactive(),
        visibilityThreshold = 0.001f,
        label = "pressScale",
    )
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

/**
 * A small expressive "pop" when something becomes selected or switched on: it
 * dips and springs back a touch past full size before settling. Nothing happens
 * on the first composition, so screens don't bounce as they appear.
 */
@Composable
fun Modifier.selectionPop(selected: Boolean, dip: Float = 0.9f): Modifier {
    val reduced = LocalReducedMotion.current
    val scale = remember { Animatable(1f, visibilityThreshold = 0.001f) }
    var previous by remember { mutableStateOf(selected) }
    LaunchedEffect(selected, reduced) {
        val justSelected = selected && !previous
        previous = selected
        if (reduced) {
            scale.snapTo(1f)
        } else {
            if (justSelected) scale.snapTo(dip)
            if (scale.value != 1f) scale.animateTo(1f, EzMotion.bouncy())
        }
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

@Composable
fun Modifier.libraryBackground(): Modifier = waveBackground(reader = false)

@Composable
fun Modifier.readerBackground(): Modifier = waveBackground(reader = true)

// Record only the wallpaper. Text, document canvases and video surfaces stay on their own layers.
@Composable
private fun Modifier.waveBackground(reader: Boolean): Modifier {
    val palette = LocalEzPalette.current
    if (LocalReduceTransparency.current) return background(palette.background)
    if (Build.VERSION.SDK_INT >= 33 && LocalView.current.isHardwareAccelerated) {
        val shader = remember { compileGlassShader(WaveShader) }
        if (shader != null) return shaderBackground(shader, palette.dark, reader)
    }
    return drawWithCache {
        val base = Brush.verticalGradient(if (reader) palette.readerBase else palette.waveBase)
        val glow = Brush.radialGradient(
            listOf(if (reader) palette.readerGlow else palette.waveGlowTop, Color.Transparent),
            Offset(size.width * 0.85f, size.height * 0.1f), size.width.coerceAtLeast(1f),
        )
        val bottom = Brush.radialGradient(
            listOf(palette.waveGlowBottom, Color.Transparent),
            Offset(0f, size.height * 0.75f), size.width.coerceAtLeast(1f),
        )
        onDrawBehind {
            drawRect(base)
            drawRect(glow)
            if (!reader) {
                drawRect(bottom)
                drawRibbon(palette, top = true)
            }
            drawRibbon(palette, top = false, alpha = if (reader) 0.32f else 1f)
        }
    }
}

@TargetApi(33)
internal fun compileGlassShader(source: String): RuntimeShader? = try {
    RuntimeShader(source)
} catch (failure: IllegalArgumentException) {
    android.util.Log.w("XfilesGlass", "Shader unavailable, using standard glass", failure)
    null
}

@TargetApi(33)
private fun Modifier.shaderBackground(shader: RuntimeShader, dark: Boolean, reader: Boolean): Modifier {
    return drawWithCache {
        shader.setFloatUniform("bounds", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
        shader.setFloatUniform("dark", if (dark) 1f else 0f)
        shader.setFloatUniform("intensity", if (reader) 0.35f else 1f)
        val brush = ShaderBrush(shader)
        // The shader is costly for every pixel. Its own layer keeps the finished picture, so a frame that
        // only scrolls the content over it copies the picture instead of working it out again.
        val wallpaper = obtainGraphicsLayer()
        wallpaper.compositingStrategy = CompositingStrategy.Offscreen
        wallpaper.apply { record { drawRect(brush) } }
        onDrawBehind { drawLayer(wallpaper) }
    }
}

// Soft silk folds: each fold has one crisp side and one that fades, and no hard outlines.
private const val WaveShader = """
uniform float2 bounds;
uniform float dark;
uniform float intensity;
float fold(float d, float soft, float reach) {
    return smoothstep(-soft, soft, d) * (1.0 - smoothstep(0.0, reach, d));
}
half4 main(float2 point) {
    float2 uv = point / bounds;
    float x = uv.x;
    float y = uv.y;
    float sway = 0.075 * sin(5.2 * x + 0.4) + 0.016 * sin(9.0 * x + 2.0);
    float flare = 0.55 + 0.90 * x;
    float upper = y + x * 0.80 - 0.62 + sway;
    float middle = y + x * 0.52 - 0.80 + 0.55 * sway;
    float lower = y + x * 0.62 - 1.26 - 0.7 * sway;
    float3 pearl = mix(float3(0.955, 0.965, 1.0), float3(0.018, 0.030, 0.068), dark);
    float3 iris = mix(float3(0.800, 0.745, 1.0), float3(0.036, 0.040, 0.100), dark);
    float3 azure = mix(float3(0.160, 0.610, 1.0), float3(0.018, 0.115, 0.310), dark);
    float3 aqua = mix(float3(0.560, 0.930, 1.0), float3(0.026, 0.155, 0.370), dark);
    float3 base = mix(pearl, iris, smoothstep(0.75, 1.75, y + x * 0.55));
    float3 silk = mix(base, aqua, 0.50 * fold(upper + 0.10, 0.14, 0.46 * flare));
    silk = mix(silk, azure, 0.90 * fold(upper, 0.014, 0.26 * flare));
    silk = mix(silk, aqua, 0.84 * fold(middle, 0.018, 0.22 * flare));
    silk = mix(silk, azure, 0.46 * fold(middle - 0.09, 0.050, 0.20));
    silk = mix(silk, iris, 0.70 * smoothstep(0.10, 0.42, middle));
    silk = mix(silk, azure, 0.46 * fold(lower, 0.020, 0.20));
    float sheen = 0.5 * exp(-2600.0 * (upper - 0.020) * (upper - 0.020));
    sheen += 0.4 * exp(-2200.0 * (middle - 0.026) * (middle - 0.026));
    sheen += 0.3 * exp(-2600.0 * (lower - 0.024) * (lower - 0.024));
    float3 light = mix(float3(1.0), float3(0.150, 0.330, 0.560), dark);
    silk = mix(silk, light, sheen * mix(0.72, 0.45, dark));
    float3 rgb = mix(base, silk, intensity);
    return half4(half3(rgb), 1.0);
}
"""

/**
 * A flowing ribbon across the top right or the bottom: a filled wave with a
 * glossy crest line along its edge, as in the mockup.
 */
private fun DrawScope.drawRibbon(palette: EzPalette, top: Boolean, alpha: Float = 1f) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val colors = if (top) palette.ribbonTop else palette.ribbonBottom
    val start = if (top) 0.67f else 1.08f
    val end = if (top) -0.09f else 0.54f
    val sheen = Brush.horizontalGradient(listOf(Color.Transparent, palette.glassEdgeTop, Color.Transparent))
    for (layer in 0..2) {
        val shift = layer * 0.045f
        val edge = Path().apply {
            moveTo(0f, h * (start + shift))
            cubicTo(w * 0.36f, h * (start - 0.29f + shift),
                w * 0.68f, h * (end + 0.45f + shift), w, h * (end + shift * 2))
        }
        val wave = Path().apply {
            addPath(edge)
            lineTo(w, h * (end + shift * 2 + 0.21f))
            cubicTo(w * 0.59f, h * (end + 0.37f + shift),
                w * 0.34f, h * (start - 0.04f + shift), 0f, h * (start + shift + 0.09f))
            close()
        }
        val highlight = Brush.linearGradient(
            listOf(Color.Transparent, colors[layer], colors[layer].copy(alpha = 0.12f)),
            Offset(w * 0.31f, h * (start - 0.36f + shift)), Offset(w, h * (end + 0.54f + shift)),
        )
        drawPath(wave, highlight, alpha = alpha)
        drawPath(edge, sheen, alpha = alpha * 0.2f, style = Stroke(width = 3.dp.toPx()))
    }
}

@Composable
fun Modifier.glassScreen(): Modifier {
    val palette = LocalEzPalette.current
    return drawWithCache {
        val tint = palette.glassTop.copy(alpha = if (palette.dark) 0.12f else 0.18f)
        val reflection = Brush.linearGradient(
            0f to tint,
            0.34f to tint.copy(alpha = tint.alpha * 0.36f),
            0.70f to Color.Transparent,
            1f to palette.glassBottom.copy(alpha = if (palette.dark) 0.12f else 0.22f),
            start = Offset(0f, 0f),
            end = Offset(size.width, size.height),
        )
        val topLight = Brush.verticalGradient(
            0f to palette.glassGlow.copy(alpha = if (palette.dark) 0.07f else 0.26f),
            1f to Color.Transparent,
            endY = (size.height * 0.36f).coerceAtLeast(1f),
        )
        onDrawBehind {
            drawRect(reflection)
            drawRect(topLight)
        }
    }
}
