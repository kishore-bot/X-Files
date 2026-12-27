package com.xfiles.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xfiles.core.documents.FileEntry
import com.xfiles.core.documents.FolderChild
import com.xfiles.design.BarIconButton
import com.xfiles.design.EzColors
import com.xfiles.design.EzIcons
import com.xfiles.design.EzShapes
import com.xfiles.design.EzSpinner
import com.xfiles.design.EzTopBar
import com.xfiles.design.glassCard
import kotlinx.coroutines.delay

@Composable
internal fun FolderBrowser(
    browse: LibraryFolderBrowse,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onFolder: (FolderChild) -> Unit,
    onFile: (FileEntry) -> Unit,
) {
    BackHandler(onBack = onBack)
    val contents = browse.contents
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        EzTopBar(browse.title, onBack) {
            if (browse.loading && contents != null) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { EzSpinner() }
            } else {
                BarIconButton(EzIcons.Refresh, "Refresh folder", onRefresh)
            }
        }
        if (browse.loading && contents == null) {
            // Most folders open at once; the loader must not blink for them.
            val slow by produceState(false) {
                delay(120)
                value = true
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (slow) LoadingMessage("Loading files…")
            }
        }
        browse.error?.let { SearchNote(it, warning = true) }
        if (contents != null) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (contents.reachedLimit) item { SearchNote("This folder has more items than Xfiles can list.") }
                if (contents.folders.isEmpty() && contents.files.isEmpty()) {
                    item { EmptyMessage("Empty folder", "Files and folders will appear here.", EzIcons.Folder) }
                }
                items(contents.folders, key = { "folder:${it.id}" }) { folder ->
                    BrowseFolderRow(folder.name) { onFolder(folder) }
                }
                items(contents.files, key = { "file:${it.uri}" }) { file ->
                    FileRow(
                        file = file,
                        isPicked = false,
                        selecting = false,
                        onOpen = { onFile(file) },
                        onToggle = {},
                        onLongPress = {},
                    )
                }
            }
        }
    }
}

@Composable
internal fun BrowseFolderRow(name: String, onOpen: () -> Unit) {
    Row(
        RowGutter.fillMaxWidth().glassCard(EzShapes.Card, 0.5f)
            .clickable(role = Role.Button, onClick = onOpen).padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(EzIcons.Folder, null, tint = EzColors.Primary, modifier = Modifier.size(22.dp))
        Text(
            name,
            modifier = Modifier.weight(1f),
            color = EzColors.Text,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(EzIcons.ChevronRight, null, tint = EzColors.TextSecondary, modifier = Modifier.size(18.dp))
    }
}
