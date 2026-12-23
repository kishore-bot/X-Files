package com.xfiles.feature.reader

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import com.xfiles.design.mediaGlass
import com.xfiles.design.EzShapes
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
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Row(
            modifier.fillMaxWidth()
                .windowInsetsPadding(insets)
                .padding(horizontal = 12.dp, vertical = if (landscape) 4.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            IconButton(onClick = onClose, modifier = Modifier.size(48.dp).mediaGlass(CircleShape)) {
                Icon(EzIcons.Back, "Back to library")
            }
            Text(
                title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(Modifier.mediaGlass(EzShapes.Pill), verticalAlignment = Alignment.CenterVertically) {
                if (onFily != null) FilyButton {
                    onMenuOpen(false)
                    onFily()
                }
                ViewerSettings(actions, menuOpen, onMenuOpen)
            }
        }
    }
}
