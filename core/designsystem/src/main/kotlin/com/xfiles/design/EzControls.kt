package com.xfiles.design

import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties

/** Control chrome over changing content such as video, photos, and pages. */
@Composable
fun EzControlBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    CompositionLocalProvider(LocalContentColor provides EzColors.Text) {
        Row(
            modifier.fillMaxWidth().glassBar(strength = 0.78f).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

class EzControlAction(val label: String, val icon: ImageVector, val onClick: () -> Unit)

@Composable
fun EzGlassDropdown(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    properties: PopupProperties = PopupProperties(focusable = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = MaterialTheme.shapes.large
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = Modifier.glassPanel(shape, 0.dp),
        properties = properties,
        shape = shape,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        content = content,
    )
}

/** An anchored menu of labelled actions. It scrolls when there are more than fit. */
@Composable
fun EzControlMenu(actions: List<EzControlAction>, open: Boolean, onOpen: (Boolean) -> Unit) {
    if (actions.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    Box {
        IconToggleButton(
            checked = open,
            onCheckedChange = onOpen,
            colors = IconButtonDefaults.iconToggleButtonColors(
                checkedContainerColor = colors.primaryContainer,
                checkedContentColor = colors.onPrimaryContainer,
            ),
        ) { Icon(EzIcons.More, "Viewer settings") }
        EzGlassDropdown(
            expanded = open,
            onDismissRequest = { onOpen(false) },
            properties = PopupProperties(focusable = false),
        ) {
            actions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label) },
                    leadingIcon = { Icon(action.icon, null, tint = colors.primary) },
                    onClick = { onOpen(false); action.onClick() },
                )
            }
        }
    }
}

/** A modal surface for controls above a viewer. The platform sheet consumes its own system insets. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EzControlSheet(
    onDismiss: () -> Unit,
    skipPartiallyExpanded: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = skipPartiallyExpanded),
        shape = EzShapes.Sheet,
        containerColor = Color.Transparent,
        contentColor = colors.onSurface,
        scrimColor = Color.Black.copy(alpha = 0.32f),
        dragHandle = null,
    ) {
        Column(Modifier.fillMaxWidth().glassPanel(EzShapes.Sheet, 0.dp)) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                BottomSheetDefaults.DragHandle()
            }
            content()
        }
    }
}
