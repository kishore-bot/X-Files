package com.xfiles.design

import androidx.compose.runtime.SideEffect
import androidx.compose.material3.SliderState
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** A glass option: clear when idle, blue-tinted with a blue outline when [selected]. [onMedia] suits a camera or video. */
@Composable
fun EzFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onMedia: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val base = modifier.heightIn(min = 40.dp).alpha(if (enabled) 1f else 0.45f).pressScale(interaction)
    val surface = when {
        onMedia -> base.mediaGlass(EzShapes.Pill)
            .then(if (selected) Modifier.border(2.dp, EzColors.PrimaryLight, EzShapes.Pill) else Modifier)
        selected -> base.glassSelected(EzShapes.Pill)
        else -> base.glassCard(EzShapes.Pill, 0.4f)
    }
    val ink = if (onMedia) Color.White else if (selected) EzColors.Accent else EzColors.Text
    Box(
        surface
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Checkbox, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides ink) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge, label)
        }
    }
}

/** The app's slider: a slim blue track and a round white thumb. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EzSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val start = valueRange.start
    val end = valueRange.endInclusive
    val interaction = remember { MutableInteractionSource() }
    // Only the state overload takes a custom thumb and track; the caller still owns the value.
    val state = remember(start, end) { SliderState(value = value.coerceIn(start, end), valueRange = start..end) }
    SideEffect { state.value = value.coerceIn(start, end) }
    val rest = EzColors.SliderTrack
    Slider(
        state = state,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier,
        thumb = {
            Box(
                Modifier.size(22.dp).shadow(3.dp, CircleShape)
                    .background(if (enabled) Color.White else rest, CircleShape),
            )
        },
        track = { slider ->
            Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                val radius = CornerRadius(size.height / 2f)
                val span = end - start
                val length = if (span > 0f) size.width * ((slider.value - start) / span).coerceIn(0f, 1f) else 0f
                drawRoundRect(rest, cornerRadius = radius)
                if (enabled && length > 0f) {
                    drawRoundRect(
                        EzColors.Primary,
                        topLeft = Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - length else 0f, 0f),
                        size = Size(length, size.height),
                        cornerRadius = radius,
                    )
                }
            }
        },
    )
}

/** Material's alert dialog on the app's frosted glass panel. */
@Composable
fun EzAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier.glassPanel(EzShapes.Dialog),
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        shape = EzShapes.Dialog,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
    )
}
