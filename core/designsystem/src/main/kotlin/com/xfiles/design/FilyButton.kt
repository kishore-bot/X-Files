package com.xfiles.design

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
        modifier = Modifier.size(48.dp).floatingGlass(CircleShape),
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
