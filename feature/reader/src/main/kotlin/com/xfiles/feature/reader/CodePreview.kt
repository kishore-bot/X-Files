package com.xfiles.feature.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.xfiles.design.EzOptionMenu
import com.xfiles.design.rememberHaptics
import com.xfiles.documents.code.CodeFold
import com.xfiles.documents.code.CodeFolding
import com.xfiles.documents.code.SourceCodeExtensions
import com.xfiles.documents.code.SourceCodeFileNames

/** Whether [name] is source code the code viewer should show. */
internal fun isSourceCode(name: String): Boolean {
    val lower = name.lowercase()
    return lower.substringAfterLast('.', "") in SourceCodeExtensions || lower in SourceCodeFileNames
}

/**
 * Source code with line numbers, syntax colours (CodeHighlight) and folding of blocks, comments and
 * imports (CodeFolding). The whole file is highlighted once, then each line is a slice of it, so
 * multi-line strings and comments keep their colour; only visible lines are composed. "Expand all" and
 * "Collapse all" open or fold every region at once.
 */
@Composable
internal fun CodePreview(
    text: String,
    fileName: String,
    truncated: Boolean = false,
    language: String = fileName.substringAfterLast('.').lowercase(),
) {
    val palette = LocalReaderColors.current
    val haptics = rememberHaptics()
    val source = remember(text) { text.replace("\r\n", "\n").replace('\r', '\n') }
    val lines = remember(source) { source.split('\n') }
    val starts = remember(lines) { lines.runningFold(0) { at, line -> at + line.length + 1 } }
    val highlighted = remember(source, language, palette) {
        highlightCode(language, source, palette.dark, palette.page) ?: AnnotatedString(source)
    }
    val folds = remember(lines, language) { CodeFolding.regions(lines, language).associateBy { it.start } }
    val collapsed = remember(source) { mutableStateSetOf<Int>() }
    var wrap by rememberSaveable(fileName) { mutableStateOf(false) }
    // Visible line indices, skipping lines inside collapsed folds; a Sequence keeps it lazy per pass.
    val visible = remember(lines, folds, collapsed.toSet()) {
        sequence {
            var line = 0
            while (line < lines.size) {
                yield(line)
                val fold = folds[line]
                line = if (fold != null && line in collapsed) fold.lastHidden + 1 else line + 1
            }
        }.toList()
    }
    val scale = LocalTextScale.current
    val gutter = ((lines.size.toString().length * 9 + 27) * LocalDensity.current.fontScale * scale).dp
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp * scale, lineHeight = 20.sp * scale)
    Box(Modifier.fillMaxSize().pagePanel()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().background(palette.header).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(wrap, onClick = { wrap = !wrap }, label = { Text("Wrap lines") })
                if (folds.isNotEmpty()) {
                    EzOptionMenu(
                        options = listOf(false, true),
                        selected = null,
                        optionLabel = { if (it) "Collapse all" else "Expand all" },
                        onSelect = { fold ->
                            collapsed.clear()
                            if (fold) collapsed.addAll(folds.keys)
                            haptics.confirm()
                        },
                        placeholder = "Folding",
                    )
                }
            }
            HorizontalDivider(color = palette.grid.copy(alpha = 0.35f))
            if (truncated) Text("Showing the beginning of this file.", Modifier.padding(12.dp), color = palette.secondary)
            val progress = LocalViewerProgress.current
            val saved = remember(progress) { progress?.read("code")?.split(':').orEmpty() }
            val line = (saved.getOrNull(0)?.toIntOrNull() ?: 0).coerceIn(0, lines.lastIndex)
            val index = visible.binarySearch(line).let { if (it >= 0) it else (-it - 2).coerceAtLeast(0) }
            val codeList = rememberLazyListState(index, saved.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(0) ?: 0)
            SaveViewerProgress("code") {
                visible.getOrNull(codeList.firstVisibleItemIndex)?.let { "$it:${codeList.firstVisibleItemScrollOffset}" }
                    .takeIf { codeList.layoutInfo.totalItemsCount > 0 }
            }
            val horizontal = rememberViewerScroll("code-x")
            RegisterViewerScroll(codeList) { LazyScroll(codeList) }
            val codeWidth = if (wrap) Modifier else Modifier.horizontalScroll(horizontal)
            SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(state = codeList, modifier = codeWidth.fillMaxSize(), contentPadding = PaddingValues(vertical = 10.dp)) {
                    items(visible, key = { it }) { index ->
                        val fold: CodeFold? = folds[index]
                        val isCollapsed = index in collapsed
                        Row(Modifier.fillMaxWidth()) {
                            DisableSelection {
                                val toggle = if (fold == null) Modifier else Modifier.clickable(
                                    role = Role.Button,
                                    onClickLabel = if (isCollapsed) "Expand code block" else "Fold code block",
                                ) {
                                    if (!collapsed.remove(index)) collapsed.add(index)
                                    haptics.tick()
                                }
                                Text(
                                    "${index + 1}  " + if (fold == null) " " else if (isCollapsed) "▸" else "▾",
                                    Modifier.width(gutter)
                                        .offset { IntOffset(if (wrap) 0 else horizontal.value, 0) }
                                        .zIndex(1f)
                                        .background(palette.header)
                                        .then(toggle)
                                        .padding(end = 6.dp),
                                    style = mono,
                                    color = palette.secondary,
                                    textAlign = TextAlign.End,
                                    maxLines = 1,
                                )
                            }
                            val start = starts[index].coerceAtMost(highlighted.length)
                            val end = (start + lines[index].length).coerceAtMost(highlighted.length)
                            val line = highlighted.subSequence(start, end)
                            Text(
                                if (isCollapsed && fold != null) buildAnnotatedString {
                                    append(line)
                                    append(' ')
                                    withStyle(SpanStyle(color = palette.secondary, background = palette.header)) {
                                        append(CodeFolding.placeholder(fold, lines))
                                    }
                                } else line,
                                Modifier.padding(start = 10.dp, end = 16.dp),
                                style = mono,
                                color = palette.text,
                                softWrap = wrap,
                            )
                        }
                    }
                }
            }
        }
    }
}
