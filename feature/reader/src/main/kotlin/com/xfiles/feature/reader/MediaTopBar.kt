package com.xfiles.feature.reader

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xfiles.design.EzIcons
import com.xfiles.design.FilyButton

@Composable
internal fun MediaTopBar(
    title: String,
    onClose: () -> Unit,
    onFily: (() -> Unit)?,
    actions: List<ReaderAction>,
    menuOpen: Boolean,
    onMenuOpen: (Boolean) -> Unit,
    landscape: Boolean,
    modifier: Modifier = Modifier,
) {
    val insets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
    if (landscape) {
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Row(
                modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent)))
                    .windowInsetsPadding(insets)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) { Icon(EzIcons.Back, "Back to library") }
                Text(
                    title,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (onFily != null) FilyButton {
                    onMenuOpen(false)
                    onFily()
                }
            }
        }
        return
    }
    ReaderTopBar(
        title = title,
        backEnabled = true,
        onBack = onClose,
        onFily = onFily,
        actions = actions,
        settingsOpen = menuOpen,
        onSettingsOpen = onMenuOpen,
        modifier = modifier
            .windowInsetsPadding(insets)
            .padding(8.dp),
    )
}
