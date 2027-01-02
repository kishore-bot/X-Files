package com.xfiles.design

import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private const val Spokes = 8
private const val StepMillis = 100L

/**
 * The loader: a ring of spokes with one bright spoke going round and the rest fading behind it. It moves in steps,
 * so it is drawn ten times a second, and it keeps turning when animations are off: a still one looks stuck.
 */
@Composable
fun EzSpinner(modifier: Modifier = Modifier, size: Dp = 20.dp, color: Color = EzColors.TextSecondary) {
    var lead by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) withInfiniteAnimationFrameMillis { lead = (it / StepMillis % Spokes).toInt() }
    }
    Canvas(modifier.size(size).progressSemantics()) {
        val radius = this.size.minDimension / 2
        val width = radius * 0.24f
        val from = Offset(center.x, center.y - radius + width / 2)
        val to = Offset(center.x, center.y - radius * 0.5f)
        for (spoke in 0 until Spokes) {
            val behind = (lead - spoke + Spokes) % Spokes
            val strength = 1f - 0.8f * behind / (Spokes - 1)
            rotate(spoke * 360f / Spokes) {
                drawLine(color, from, to, width, StrokeCap.Round, alpha = strength)
            }
        }
    }
}
