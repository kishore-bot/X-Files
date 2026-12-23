package com.xfiles.design

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf

val LocalFilyOpen = compositionLocalOf { false }

@Composable
fun FilyButton(onClick: () -> Unit) {
    val open = LocalFilyOpen.current
    val colors = MaterialTheme.colorScheme
    val haptics = rememberHaptics()
    IconToggleButton(
        modifier = Modifier.size(48.dp),
        checked = open,
        onCheckedChange = { haptics.tick(); onClick() },
        colors = IconButtonDefaults.iconToggleButtonColors(
            checkedContainerColor = colors.primaryContainer,
            checkedContentColor = colors.onPrimaryContainer,
        ),
    ) {
        Icon(EzIcons.Mic, if (open) "Close Fily" else "Ask Fily", modifier = Modifier.size(24.dp))
    }
}

/** Fily's glass orb, beside the library's header bar. */
@Composable
fun FilyOrb(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val haptics = rememberHaptics()
    Box(
        modifier
            .size(48.dp)
            .pressScale(interaction, 0.9f)
            .raised(CircleShape, 8.dp, Color(0xFF5B5BFF))
            .clip(CircleShape)
            .drawWithCache {
                val body = Brush.linearGradient(listOf(Color(0xFF7FE9FF), Color(0xFF2F7BFF), Color(0xFF7A4DFF), Color(0xFFE79BFF)))
                val core = Brush.radialGradient(
                    listOf(Color(0xFF1747E0).copy(alpha = 0.75f), Color.Transparent),
                    Offset(size.width * 0.52f, size.height * 0.56f), (size.width * 0.38f).coerceAtLeast(1f),
                )
                val shine = Brush.radialGradient(
                    listOf(Color.White.copy(alpha = 0.85f), Color.Transparent),
                    Offset(size.width * 0.32f, size.height * 0.2f), (size.width * 0.34f).coerceAtLeast(1f),
                )
                onDrawBehind {
                    drawRect(body)
                    drawRect(core)
                    drawRect(shine)
                }
            }
            .border(1.dp, Color.White.copy(alpha = 0.6f), CircleShape)
            .clickable(interaction, indication = null, role = Role.Button) {
                haptics.tick()
                onClick()
            }
            .semantics { contentDescription = "Ask Fily" },
    )
}
