package com.xfiles.feature.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xfiles.design.EzIcons
import com.xfiles.design.rememberHaptics
import com.xfiles.documents.code.CodeFold
import com.xfiles.documents.code.CodeFolding
import com.xfiles.documents.code.SourceCodeExtensions
import com.xfiles.documents.code.SourceCodeFileNames
import kotlin.math.ceil
import kotlin.math.floor

/** Whether [name] is source code the code viewer should show. */
internal fun isSourceCode(name: String): Boolean {
    val lower = name.lowercase()
    return lower.substringAfterLast('.', "") in SourceCodeExtensions || lower in SourceCodeFileNames
}

/**
 * Source is highlighted as one document so multi-line strings and comments keep their colour.
 * Search and navigation operate on source line numbers independently of wrapping and folding.
 */
@Composable
internal fun CodePreview(
    text: String,
    fileName: String,
    truncated: Boolean = false,
    language: String = fileName.substringAfterLast('.').lowercase(),
    searching: Boolean,
    onSearchOpen: () -> Unit,
    onSearchClose: () -> Unit,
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
    val locations = remember(lines, language, folds) { codeOutline(lines, language, folds.values) }
    val collapsed = remember(source) { mutableStateSetOf<Int>() }
    var wrap by rememberSaveable(fileName) { mutableStateOf(false) }
    var outlineOpen by rememberSaveable(fileName) { mutableStateOf(false) }
    var jumpOpen by rememberSaveable(fileName) { mutableStateOf(false) }
    var targetLine by remember(source) { mutableIntStateOf(-1) }
    val folded = collapsed.toSet()
    val visible = remember(lines, folds, folded) { visibleCodeLines(lines.size, folds, folded) }
    val search = rememberTextFieldState()
    val query = if (searching) search.text.toString() else ""
    val matches = remember(source, query) { textMatches(source, query) }
    var matchIndex by remember(source, query) { mutableIntStateOf(0) }
    val selected = matches.getOrNull(matchIndex)
    val selectedLine = selected?.let { match ->
        val index = starts.binarySearch(match.first)
        if (index >= 0) index else -index - 2
    }
    val progress = LocalViewerProgress.current
    val saved = remember(progress) { progress?.read("code")?.split(':').orEmpty() }
    val savedLine = (saved.getOrNull(0)?.toIntOrNull() ?: 0).coerceIn(lines.indices)
    val savedIndex = visible.binarySearch(savedLine).let { if (it >= 0) it else (-it - 2).coerceAtLeast(0) }
    val codeList = rememberLazyListState(savedIndex, saved.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(0) ?: 0)
    SaveViewerProgress("code") {
        visible.getOrNull(codeList.firstVisibleItemIndex)?.let { "$it:${codeList.firstVisibleItemScrollOffset}" }
            .takeIf { codeList.layoutInfo.totalItemsCount > 0 }
    }
    val horizontal = rememberViewerScroll("code-x")
    RegisterViewerScroll(codeList) { LazyScroll(codeList) }

    fun goTo(line: Int) {
        val expanded = collapsed.filter { start -> line > start && line <= folds.getValue(start).lastHidden }
        collapsed.removeAll(expanded.toSet())
        val updated = if (expanded.isEmpty()) visible else visibleCodeLines(lines.size, folds, collapsed)
        val index = updated.binarySearch(line)
        if (index >= 0) codeList.requestScrollToItem(index)
        targetLine = line
    }
    LaunchedEffect(selected, selectedLine) {
        if (selected != null && selectedLine != null) goTo(selectedLine)
    }

    val scale = LocalTextScale.current
    val density = LocalDensity.current
    val gutter = maxOf(48.dp, (lines.size.toString().length * 9 * density.fontScale * scale + 28).dp)
    val gutterPx = with(density) { (gutter + 24.dp).roundToPx() }
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp * scale, lineHeight = 22.sp * scale)
    val codeStyle = if (wrap) mono.copy(textIndent = TextIndent(restLine = 12.sp * scale)) else mono
    val measurer = rememberTextMeasurer()
    val indentSize = if (language in setOf("sh", "bash", "zsh", "yaml", "yml")) 2 else 4
    val guideStep = remember(measurer, mono, indentSize) {
        measurer.measure(" ".repeat(indentSize), style = mono).size.width.toFloat()
    }
    val chromeVisible = LocalViewerChrome.current.visible
    val divider = palette.grid.copy(alpha = 0.35f)
    val currentLine = visible.getOrNull(codeList.firstVisibleItemIndex) ?: 0

    if (outlineOpen) {
        CodeOutlineSheet(
            locations = locations,
            hasFolds = folds.isNotEmpty(),
            onJump = { line ->
                outlineOpen = false
                goTo(line)
                haptics.confirm()
            },
            onFoldAll = { fold ->
                collapsed.clear()
                if (fold) collapsed.addAll(folds.keys)
                outlineOpen = false
                haptics.confirm()
            },
            onDismiss = { outlineOpen = false },
        )
    }
    if (jumpOpen) {
        CodeJumpDialog(
            line = currentLine,
            lineCount = lines.size,
            onJump = { line ->
                jumpOpen = false
                goTo(line)
                haptics.confirm()
            },
            onDismiss = { jumpOpen = false },
        )
    }

    Column(Modifier.fillMaxSize().pagePanel()) {
        if (searching) {
            Box(Modifier.padding(start = 8.dp, end = 4.dp, top = 6.dp)) {
                TextFindBar(
                    search = search,
                    result = when {
                        query.isBlank() -> null
                        matches.isEmpty() -> "0 of 0"
                        else -> "${matchIndex + 1} of ${matches.size}${if (matches.size == MAX_HITS) "+" else ""}"
                    },
                    hasPrevious = matchIndex > 0,
                    hasNext = matchIndex + 1 < matches.size,
                    onPrevious = { matchIndex-- },
                    onNext = { matchIndex++ },
                    onClose = onSearchClose,
                    autoFocus = true,
                )
            }
        }
        if (chromeVisible) {
            Row(
                Modifier.fillMaxWidth().background(palette.header).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(wrap, onClick = { wrap = !wrap }, label = { Text("Wrap") })
                if (locations.isNotEmpty() || folds.isNotEmpty()) {
                    TextButton(onClick = { outlineOpen = true }) {
                        Icon(EzIcons.ListLines, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("Outline", Modifier.padding(start = 6.dp))
                    }
                }
                Spacer(Modifier.weight(1f))
                if (!searching) {
                    IconButton(onClick = onSearchOpen) { Icon(EzIcons.Search, "Find in code") }
                }
            }
            HorizontalDivider(color = divider)
        }
        if (truncated) Text("Showing the beginning of this file.", Modifier.padding(12.dp), color = palette.secondary)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val viewportWidth = maxWidth
            val codeWidth = if (wrap) Modifier else Modifier.horizontalScroll(horizontal)
            SelectionContainer(Modifier.fillMaxSize()) {
                LazyColumn(
                    state = codeList,
                    modifier = codeWidth.fillMaxSize().widthIn(min = viewportWidth),
                    contentPadding = PaddingValues(vertical = 6.dp),
                ) {
                    items(visible, key = { it }) { line ->
                        val fold = folds[line]
                        val isCollapsed = line in folded
                        val startOffset = starts[line]
                        val endOffset = startOffset + lines[line].length
                        val range = startOffset until endOffset
                        val guides = (lines[line].takeWhile { it == ' ' }.length / indentSize).coerceAtMost(16)
                        val rowText = remember(highlighted, range, matches, selected, isCollapsed, fold, palette) {
                            buildAnnotatedString {
                                append(highlighted.subSequence(startOffset, endOffset))
                                highlightTextMatches(range, matches, selected, palette)
                                if (isCollapsed && fold != null) {
                                    val count = fold.lastHidden - fold.start
                                    withStyle(SpanStyle(color = palette.secondary, background = palette.header)) {
                                        append(if (count == 1) "  …  1 line" else "  …  $count lines")
                                    }
                                }
                            }
                        }
                        val active = line == targetLine
                        val rowColor = if (active) palette.selection.copy(alpha = 0.12f) else Color.Transparent
                        val activeMatch = selected?.takeIf { line == selectedLine }
                        var matchBounds by remember(activeMatch, wrap) { mutableStateOf<Rect?>(null) }
                        val matchViewport = if (activeMatch == null || wrap) 0 else horizontal.viewportSize
                        LaunchedEffect(matchBounds, matchViewport, gutterPx) {
                            val bounds = matchBounds ?: return@LaunchedEffect
                            val available = matchViewport - gutterPx
                            if (available <= 0) return@LaunchedEffect
                            val left = floor(bounds.left).toInt()
                            val right = ceil(bounds.right).toInt()
                            val x = horizontal.value
                            when {
                                left < x -> horizontal.scrollTo(left.coerceAtLeast(0))
                                right > x + available -> horizontal.scrollTo((right - available).coerceIn(0, left.coerceAtLeast(0)))
                                else -> Unit
                            }
                        }
                        Box(Modifier.widthIn(min = viewportWidth).fillMaxWidth().background(rowColor)) {
                            Text(
                                rowText,
                                Modifier.padding(start = gutter + 10.dp, end = 14.dp).drawBehind {
                                    for (guide in 0 until guides) {
                                        val x = guide * guideStep
                                        if (x >= size.width) break
                                        drawLine(divider, start = Offset(x, 0f), end = Offset(x, size.height))
                                    }
                                },
                                style = codeStyle,
                                color = palette.text,
                                softWrap = wrap,
                                onTextLayout = { layout ->
                                    if (!wrap && activeMatch != null && !range.isEmpty()) {
                                        val start = layout.getBoundingBox(activeMatch.first - range.first)
                                        val end = layout.getBoundingBox(minOf(activeMatch.last, range.last) - range.first)
                                        matchBounds = Rect(
                                            minOf(start.left, end.left), minOf(start.top, end.top),
                                            maxOf(start.right, end.right), maxOf(start.bottom, end.bottom),
                                        )
                                    }
                                },
                            )
                            Box(Modifier.matchParentSize()) {
                                DisableSelection {
                                    CodeGutter(
                                        line = line,
                                        width = gutter,
                                        style = mono,
                                        active = active,
                                        activeBackground = rowColor,
                                        folded = isCollapsed,
                                        modifier = Modifier.offset { IntOffset(if (wrap) 0 else horizontal.value, 0) },
                                        onToggle = fold?.let {
                                            {
                                                if (!collapsed.remove(line)) collapsed.add(line)
                                                haptics.tick()
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (chromeVisible) {
            HorizontalDivider(color = divider)
            Row(
                Modifier.fillMaxWidth().background(palette.header).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(codeLanguageLabel(language), color = palette.secondary, style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.weight(1f))
                Text("${currentLine + 1} / ${lines.size}", color = palette.secondary, style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = { jumpOpen = true }) { Text("Go to line") }
            }
        }
    }
}

@Composable
private fun CodeGutter(
    line: Int,
    width: Dp,
    style: TextStyle,
    active: Boolean,
    activeBackground: Color,
    folded: Boolean,
    modifier: Modifier,
    onToggle: (() -> Unit)?,
) {
    val palette = LocalReaderColors.current
    val toggle = if (onToggle == null) Modifier else Modifier.clickable(
        role = Role.Button,
        onClickLabel = if (folded) "Expand code block" else "Fold code block",
        onClick = onToggle,
    )
    Row(
        modifier.width(width).fillMaxHeight().background(palette.header)
            .background(activeBackground).then(toggle).padding(horizontal = 5.dp),
    ) {
        Text(
            "${line + 1}", Modifier.weight(1f), style = style,
            color = if (active) palette.text else palette.secondary,
            textAlign = TextAlign.End, maxLines = 1,
        )
        Box(Modifier.padding(start = 3.dp, top = 3.dp).size(16.dp)) {
            if (onToggle != null) {
                Icon(
                    if (folded) EzIcons.ChevronRight else EzIcons.ChevronDown,
                    contentDescription = null,
                    tint = palette.secondary,
                )
            }
        }
    }
}

private fun visibleCodeLines(lineCount: Int, folds: Map<Int, CodeFold>, collapsed: Set<Int>): List<Int> = buildList {
    var line = 0
    while (line < lineCount) {
        add(line)
        line = if (line in collapsed) folds.getValue(line).lastHidden + 1 else line + 1
    }
}

private fun codeLanguageLabel(language: String): String = when (language) {
    "sh", "bash" -> "Bash"
    "kt", "kts" -> "Kotlin"
    "py", "pyw", "pyi" -> "Python"
    "js", "mjs", "cjs", "jsx" -> "JavaScript"
    "ts", "tsx" -> "TypeScript"
    "rs" -> "Rust"
    "markdown" -> "Markdown"
    else -> language.uppercase()
}
