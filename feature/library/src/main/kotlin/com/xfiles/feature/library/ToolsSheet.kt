package com.xfiles.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xfiles.design.EzBadgeColors
import com.xfiles.design.EzColors
import com.xfiles.design.EzIcons
import com.xfiles.design.EzListItem
import com.xfiles.design.EzShapes
import com.xfiles.design.GlassIconButton
import com.xfiles.design.floatingGlass
import com.xfiles.design.glassCard
import com.xfiles.design.pressScale
import com.xfiles.design.rememberFrostedBackdrop
import com.xfiles.design.rememberHaptics
import com.xfiles.design.staggeredEnter

enum class LibraryTool(val title: String, val subtitle: String, val icon: ImageVector) {
    Merge("Merge", "Combine PDFs", EzIcons.MergePages),
    Split("Split", "Save page ranges", EzIcons.SplitPages),
    Compress("Compress", "Reduce PDF size", EzIcons.CompressPages),
    Reorder("Reorder", "Move, rotate or delete pages", EzIcons.Reorder),
    Sign("Sign", "Draw a signature", EzIcons.Signature),
    Protect("Protect", "Set a password", EzIcons.Lock),
    PdfTools("All PDF tools", "Watermark, resize, export and more", EzIcons.PdfFile),
    ScanToPdf("Scan to PDF", "Use the camera, straighten and clean up pages", EzIcons.Camera),
    Codes("QR and barcode scanner", "Scan a code and copy its contents", EzIcons.ScanText),
    ImageToText("Image to text", "Read text from a photo or the camera, on this device", EzIcons.ScanText),
    ImagesToPdf("Images to PDF", "Turn pictures into one PDF", EzIcons.Image),
    TextToPdf("Text to PDF", "Type or paste text and style it", EzIcons.Lines),
    NewText("New text file", "Write notes or Markdown", EzIcons.NoteAdd),
    TidyUp("Tidy up", "Find copies and look-alikes, gather receipts and tickets", EzIcons.Sparkles),
    CompressZip("Create archive", "ZIP, TAR, TAR.GZ and 7z", EzIcons.Archive),
    ExtractArchive("Extract", "Open a ZIP and save all or selected files", EzIcons.Unarchive),
}


private val shortcuts = listOf(
    LibraryTool.Merge to EzBadgeColors.Blue, LibraryTool.Split to EzBadgeColors.Red,
    LibraryTool.Compress to EzBadgeColors.Green, LibraryTool.Reorder to EzBadgeColors.Violet,
    LibraryTool.Sign to EzBadgeColors.Orange, LibraryTool.Protect to EzBadgeColors.Indigo,
)
private val otherTools = LibraryTool.entries.filter { tool ->
    tool != LibraryTool.ScanToPdf && shortcuts.none { it.first == tool }
}

@Composable
internal fun ToolsPage(onSelect: (LibraryTool) -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    BackHandler(onBack = onDismiss)
    val haptics = rememberHaptics()
    LazyVerticalGrid(
        columns = GridCells.Adaptive(94.dp),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Tools", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.displaySmall)
                GlassIconButton(EzIcons.Close, "Close tools", onDismiss)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            ScanCard { haptics.contextClick(); onSelect(LibraryTool.ScanToPdf) }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("PDF tools", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        }
        items(shortcuts, key = { it.first.name }) { (tool, colors) ->
            val interaction = remember { MutableInteractionSource() }
            Column(
                Modifier.fillMaxWidth().heightIn(min = 98.dp).pressScale(interaction)
                    .glassCard().clickable(interaction, indication = null, role = Role.Button) {
                        haptics.contextClick()
                        onSelect(tool)
                    }.padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            ) {
                Icon(tool.icon, null, Modifier.size(32.dp), tint = EzBadgeColors.ink(colors))
                Text(tool.title, style = MaterialTheme.typography.titleSmall)
            }
        }
        items(otherTools, key = { it.name }, span = { GridItemSpan(maxLineSpan) }) { tool ->
            EzListItem(
                title = tool.title,
                supporting = tool.subtitle,
                icon = tool.icon,
                trailing = { Icon(EzIcons.ChevronRight, null, tint = EzColors.TextSecondary, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.glassCard(),
                onClick = { onSelect(tool) },
            )
        }
    }
}

@Composable
private fun ScanCard(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val backdrop = rememberFrostedBackdrop()
    Box(
        Modifier.fillMaxWidth().heightIn(max = 260.dp).aspectRatio(2f).staggeredEnter(0)
            .pressScale(interaction).clip(EzShapes.Large)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick),
    ) {
        Image(painterResource(R.drawable.scan_desk), null, backdrop.source(Modifier.matchParentSize()), contentScale = ContentScale.Crop)
        Box(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
            Box(backdrop.blur(Modifier.matchParentSize(), EzShapes.Pill).floatingGlass(strength = 0.8f))
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(EzIcons.Camera, null)
                Text("Scan to PDF", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
