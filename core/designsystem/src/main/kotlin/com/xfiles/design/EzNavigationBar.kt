package com.xfiles.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

val LocalHapticsEnabled = staticCompositionLocalOf { true }

class EzNavItem(val label: String, val icon: ImageVector, val selected: Boolean, val onClick: () -> Unit)

@Composable
fun EzNavigationBar(items: List<EzNavItem>, modifier: Modifier = Modifier, backdrop: FrostedBackdrop? = null) {
    val haptics = rememberHaptics()
    val reduced = LocalReducedMotion.current
    val selectedIndex = items.indexOfFirst { it.selected }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val surface = backdrop?.blur(Modifier.matchParentSize(), EzShapes.Pill) ?: Modifier.matchParentSize()
        Box(surface.floatingGlass(strength = 0.7f))
        val itemWidth = maxWidth / items.size.coerceAtLeast(1)
        val pillIndex by animateFloatAsState(
            selectedIndex.coerceAtLeast(0).toFloat(),
            if (reduced) snap() else EzMotion.interactive(),
            label = "navPill",
        )
        val itemPx = with(LocalDensity.current) { itemWidth.toPx() }
        if (selectedIndex >= 0) {
            Box(Modifier.matchParentSize()) {
                Box(
                    Modifier.width(itemWidth).fillMaxHeight()
                        .graphicsLayer { translationX = pillIndex * itemPx }
                        .padding(4.dp).glass(EzShapes.Pill, 0.82f),
                )
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            for (item in items) {
                val interaction = remember { MutableInteractionSource() }
                val tint by animateColorAsState(
                    if (item.selected) EzColors.Accent else EzColors.Text,
                    if (reduced) snap() else EzMotion.defaultEffects(),
                    label = "navTint",
                )
                Box(
                    Modifier.weight(1f).heightIn(min = 56.dp).pressScale(interaction)
                        .clip(EzShapes.Large)
                        .clickable(interaction, indication = null, role = Role.Tab) {
                            if (!item.selected) haptics.segment()
                            item.onClick()
                        }
                        .semantics {
                            selected = item.selected
                            contentDescription = item.label
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(item.icon, null, Modifier.size(25.dp).selectionPop(item.selected), tint)
                }
            }
        }
    }
}
