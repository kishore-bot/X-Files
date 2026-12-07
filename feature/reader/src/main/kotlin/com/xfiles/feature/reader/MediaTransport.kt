package com.xfiles.feature.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xfiles.design.EzColors
import com.xfiles.design.EzGlassDropdown
import com.xfiles.design.EzIcons
import com.xfiles.documents.formatPlaybackTime
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Give tactile feedback on each 2% of the timeline. */
private const val SCRUB_STEPS = 50

@Composable
internal fun MediaTransport(
    playing: Boolean,
    seekable: Boolean,
    position: Long,
    duration: Long,
    scrubFraction: Float?,
    repeatOne: Boolean?,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onForward: () -> Unit,
    onRepeat: () -> Unit,
    onScrub: (Float) -> Unit,
    onScrubFinished: () -> Unit,
    onScrubCancelled: () -> Unit,
    fullscreen: Boolean?,
    onFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
    landscapeSettings: (@Composable () -> Unit)? = null,
    landscapeRowModifier: Modifier = Modifier,
) {
    val canScrub = duration > 0L && seekable
    val shown = scrubFraction ?: if (duration > 0L) (position.toDouble() / duration).toFloat().coerceIn(0f, 1f) else 0f
    val time = if (scrubFraction != null && duration > 0L) (scrubFraction.toDouble() * duration).toLong() else position
    val remaining = if (duration > 0L) "−${formatPlaybackTime((duration - time).coerceAtLeast(0))}" else null
    val insets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
    val fullscreenIcon = if (fullscreen == true) EzIcons.FullscreenExit else EzIcons.Fullscreen
    val fullscreenLabel = if (fullscreen == true) "Exit fullscreen" else "Fullscreen"

    if (landscapeSettings != null) {
        BoxWithConstraints(
            modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.86f))))
                .windowInsetsPadding(insets)
                .padding(horizontal = 12.dp),
        ) {
            val showRemaining = maxWidth >= 360.dp
            Row(
                landscapeRowModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PlaybackTimeLabel(formatPlaybackTime(time), Modifier.widthIn(max = 104.dp))
                MediaSeekBar(
                    shown, canScrub, onScrub, onScrubFinished, onScrubCancelled,
                    modifier = Modifier.weight(1f),
                    compact = true,
                )
                if (showRemaining && remaining != null) PlaybackTimeLabel(remaining, Modifier.widthIn(max = 104.dp))
                landscapeSettings()
                IconButton(onClick = onFullscreen) { Icon(fullscreenIcon, fullscreenLabel, tint = Color.White) }
            }
        }
        return
    }

    Column(
        modifier.fillMaxWidth()
            .windowInsetsPadding(insets)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Color.Black.copy(alpha = 0.78f))
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        MediaSeekBar(shown, canScrub, onScrub, onScrubFinished, onScrubCancelled, Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            PlaybackTimeLabel(formatPlaybackTime(time))
            if (remaining != null) PlaybackTimeLabel(remaining)
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            MediaPlaybackButtons(playing, seekable, onBack, onToggle, onForward)
            if (repeatOne != null) {
                RoundButton(
                    if (repeatOne) EzIcons.RepeatOne else EzIcons.Repeat,
                    if (repeatOne) "Repeat on" else "Repeat off",
                    onRepeat,
                    toggleOn = !repeatOne,
                )
            }
            if (fullscreen != null) RoundButton(fullscreenIcon, fullscreenLabel, onFullscreen)
        }
    }
}

@Composable
internal fun MediaPlaybackButtons(
    playing: Boolean,
    seekable: Boolean,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onForward: () -> Unit,
) {
    RoundButton(EzIcons.Replay10, "Back 10 seconds", onBack, enabled = seekable)
    RoundButton(if (playing) EzIcons.Pause else EzIcons.Play, if (playing) "Pause" else "Play", onToggle, large = true)
    RoundButton(EzIcons.Forward10, "Forward 10 seconds", onForward, enabled = seekable)
}

@Composable
internal fun LandscapeMediaSettings(actions: List<ReaderAction>, open: Boolean, onOpen: (Boolean) -> Unit) {
    Box {
        IconButton(onClick = { onOpen(!open) }) { Icon(EzIcons.Settings, "Player settings", tint = Color.White) }
        EzGlassDropdown(expanded = open, onDismissRequest = { onOpen(false) }) {
            actions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label) },
                    leadingIcon = { Icon(action.icon, contentDescription = null) },
                    onClick = { onOpen(false); action.onClick() },
                )
            }
        }
    }
}

@Composable
private fun PlaybackTimeLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaSeekBar(
    fraction: Float,
    enabled: Boolean,
    onScrub: (Float) -> Unit,
    onScrubFinished: () -> Unit,
    onScrubCancelled: () -> Unit,
    modifier: Modifier,
    compact: Boolean = false,
) {
    val haptics = rememberMediaHaptics()
    val scope = rememberCoroutineScope()
    val interactions = remember { MutableInteractionSource() }
    val cancel by rememberUpdatedState(onScrubCancelled)
    val finish by rememberUpdatedState(onScrubFinished)
    var lastStep by remember { mutableIntStateOf(-1) }
    var pendingFinish by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(interactions) {
        interactions.interactions.collect { interaction ->
            if (interaction is DragInteraction.Cancel) {
                pendingFinish?.cancel()
                lastStep = -1
                cancel()
            }
        }
    }
    val colors = SliderDefaults.colors(
        thumbColor = Color.White,
        activeTrackColor = EzColors.PrimaryLight,
        inactiveTrackColor = Color.White.copy(alpha = 0.34f),
    )
    // Material3 1.5 only offers custom thumb and track slots on the SliderState overload. Passing
    // onValueChange keeps the slider controlled, so mirror the playback fraction into the state.
    val state = remember { SliderState(value = fraction) }
    SideEffect { state.value = fraction }
    Slider(
        state = state,
        onValueChange = { value ->
            pendingFinish?.cancel()
            val step = (value * SCRUB_STEPS).toInt()
            if (step != lastStep) {
                lastStep = step
                haptics.tick()
            }
            onScrub(value)
        },
        onValueChangeFinished = {
            lastStep = -1
            // Material dispatches onValueChangeFinished on drag cancellation as well.
            pendingFinish = scope.launch {
                withFrameNanos { }
                finish()
            }
        },
        enabled = enabled,
        colors = colors,
        interactionSource = interactions,
        modifier = modifier.semantics { contentDescription = "Seek" },
        thumb = {
            if (compact) {
                Box(Modifier.size(12.dp).background(Color.White.copy(alpha = if (enabled) 1f else 0.45f), CircleShape))
            } else {
                SliderDefaults.Thumb(interactions, colors = colors, enabled = enabled)
            }
        },
        track = { slider ->
            if (compact) {
                Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                    val radius = CornerRadius(size.height / 2f)
                    val length = size.width * slider.value
                    drawRoundRect(Color.White.copy(alpha = if (enabled) 0.36f else 0.18f), cornerRadius = radius)
                    if (enabled && length > 0f) {
                        val start = if (layoutDirection == LayoutDirection.Rtl) size.width - length else 0f
                        drawRoundRect(
                            EzColors.PrimaryLight,
                            topLeft = Offset(start, 0f),
                            size = Size(length, size.height),
                            cornerRadius = radius,
                        )
                    }
                }
            } else {
                SliderDefaults.Track(slider, colors = colors, enabled = enabled)
            }
        },
    )
}
