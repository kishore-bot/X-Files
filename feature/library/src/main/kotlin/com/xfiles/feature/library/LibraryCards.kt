package com.xfiles.feature.library

import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xfiles.core.documents.FileEntry
import com.xfiles.core.documents.PlaybackProgress
import com.xfiles.design.BarIconButton
import com.xfiles.design.EzColors
import com.xfiles.design.EzIcons
import com.xfiles.design.EzShapes
import com.xfiles.design.EzSpacing
import com.xfiles.design.EzTextButton
import com.xfiles.design.FileNameStyle
import com.xfiles.design.FileTypeTile
import com.xfiles.design.glassCard
import com.xfiles.design.pressScale
import com.xfiles.documents.DocumentKind
import com.xfiles.documents.formatPlaybackTime

/** The most files the Recent strip shows; See All opens the full list. */
internal const val RecentStripSize = 10

/** Previews are decoded for about this size, so one bitmap serves the strip and the grid. */
private val CardPreviewSize = 200.dp

/** The most pixels on a side, so sharp screens keep about twice as many previews in the same memory. */
private const val MaxCardPreviewPx = 512

/** A large plain heading with an optional count, a busy spinner and trailing controls. */
@Composable
internal fun LibraryHeading(
    title: String,
    count: String? = null,
    busy: Boolean = false,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        RowGutter.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
                color = EzColors.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).semantics { heading() },
            )
            if (count != null) Text(count, style = MaterialTheme.typography.labelLarge, color = EzColors.TextSecondary)
            if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = EzColors.Primary)
        }
        trailing()
    }
}

/** The latest files as large cards in one row that scrolls sideways. */
@Composable
internal fun RecentStrip(files: List<FileEntry>, onSeeAll: () -> Unit, card: @Composable (FileEntry, Modifier) -> Unit) {
    Column {
        LibraryHeading("Recent") { EzTextButton("See All", onSeeAll) }
        LazyRow(
            contentPadding = PaddingValues(horizontal = EzSpacing.Gutter),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(files, key = { it.uri.toString() }, contentType = { "recent" }) { file -> card(file, Modifier.width(172.dp)) }
        }
    }
}

/**
 * A file as a card: a large preview, then its name and size. It behaves as [FileRow] does: tap opens it or
 * toggles it while selecting, and long-press starts a selection.
 */
@Composable
internal fun FileCard(
    file: FileEntry,
    isPicked: Boolean,
    selecting: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
    previewHeight: Dp = 136.dp,
    actions: FileRowActions? = null,
    marked: Boolean = false,
    playback: PlaybackProgress? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier
            .pressScale(interaction, 0.975f)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = { if (selecting) onToggle() else onOpen() },
                onLongClick = onLongPress,
                onLongClickLabel = "Select",
            )
            .semantics {
                this.selected = isPicked
                if (marked) stateDescription = "Last viewed"
            },
    ) {
        Box(
            Modifier.fillMaxWidth().height(previewHeight).glassCard(EzShapes.Medium)
                .then(if (marked || isPicked) Modifier.border(2.dp, EzColors.Accent, EzShapes.Medium) else Modifier),
        ) {
            CardPreview(file)
            if (selecting) {
                Checkbox(
                    checked = isPicked,
                    onCheckedChange = null,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).background(EzColors.DialogSurface, CircleShape).padding(4.dp),
                )
            }
            val duration = playback?.durationMs
            if (playback != null && duration != null && duration > 0L) {
                LinearProgressIndicator(
                    progress = { (playback.positionMs.toDouble() / duration).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                    color = EzColors.PrimaryLight,
                    trackColor = Color.Black.copy(alpha = 0.45f),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 4.dp, top = 8.dp, bottom = 4.dp)) {
                Text(file.name, style = FileNameStyle, color = EzColors.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val context = LocalContext.current
                val detail = if (playback != null) {
                    "Resume at ${formatPlaybackTime(playback.positionMs)}"
                } else {
                    remember(file.sizeBytes) { file.sizeBytes?.let { Formatter.formatShortFileSize(context, it) } }
                }
                if (detail != null) {
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = EzColors.TextSecondary, maxLines = 1)
                }
            }
            if (actions != null && !selecting) {
                FileMoreMenu(file, isPicked, actions, onOpen, onToggle) { open ->
                    BarIconButton(EzIcons.More, "More actions for ${file.name}", open, tint = EzColors.TextSecondary)
                }
            }
        }
    }
}

/** The picture, video frame or first page, filling the card; otherwise the type's badge on its own colour. */
@Composable
private fun CardPreview(file: FileEntry) {
    val image = rememberThumbnail(file, with(LocalDensity.current) { CardPreviewSize.roundToPx() }.coerceAtMost(MaxCardPreviewPx))
    if (image != null) {
        Image(
            image,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            // The top of a page says which document it is.
            alignment = if (file.kind == DocumentKind.Pdf) Alignment.TopCenter else Alignment.Center,
        )
    } else {
        val (label, colors) = remember(file.name) { fileBadge(file.name) }
        Box(
            Modifier.fillMaxSize().background(
                Brush.linearGradient(listOf(colors.first.copy(alpha = 0.42f), colors.second.copy(alpha = 0.22f))),
            ),
            contentAlignment = Alignment.Center,
        ) {
            FileTypeTile(label, colors, Modifier.size(width = 52.dp, height = 60.dp))
        }
    }
    if (file.kind == DocumentKind.Video) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(40.dp).background(Color.Black.copy(alpha = 0.45f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(EzIcons.Play, "Video", Modifier.size(24.dp), tint = Color.White)
            }
        }
    }
}
