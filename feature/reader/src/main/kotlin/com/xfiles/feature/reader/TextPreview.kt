package com.xfiles.feature.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xfiles.core.documents.FilePreview
import com.xfiles.design.EzIcons

@Composable
internal fun TextPreview(
    preview: FilePreview.Text,
    showSearch: Boolean,
    onSearchClose: () -> Unit,
) {
    val content = remember(preview.content) { preview.content.replace("\r\n", "\n").replace('\r', '\n') }
    val palette = LocalReaderColors.current
    val scale = LocalTextScale.current
    val bodyStyle = MaterialTheme.typography.bodyLarge.copy(
        fontSize = 16.sp * scale,
        lineHeight = 24.sp * scale,
        letterSpacing = 0.sp,
    )
    val sections = remember(content) { textSections(content) }
    val search = rememberTextFieldState()
    val query = if (showSearch) search.text.toString() else ""
    val matches = remember(content, query) { textMatches(content, query) }
    var current by remember(content, query) { mutableIntStateOf(0) }
    val list = rememberViewerList("text", sections.size + if (preview.truncated) 1 else 0)
    RegisterViewerScroll(list) { LazyScroll(list) }
    val selected = matches.getOrNull(current)
    LaunchedEffect(selected) {
        if (selected != null) {
            val index = sections.binarySearch { it.first - selected.first }
            val section = if (index >= 0) index else -index - 2
            list.scrollToItem(section.coerceAtLeast(0) + if (preview.truncated) 1 else 0)
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showSearch) {
            TextFindBar(
                search = search,
                result = when {
                    query.isEmpty() -> null
                    matches.isEmpty() -> "0 / 0"
                    else -> "${current + 1} / ${matches.size}${if (matches.size == MAX_HITS) "+" else ""}"
                },
                hasPrevious = current > 0,
                hasNext = current + 1 < matches.size,
                onPrevious = { current-- },
                onNext = { current++ },
                onClose = onSearchClose,
            )
        }
        SelectionContainer(Modifier.weight(1f).fillMaxWidth().pagePanel(corner = 4.dp)) {
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 22.dp, bottom = 40.dp),
            ) {
                val measure = Modifier.widthIn(max = 752.dp).fillMaxWidth()
                if (preview.truncated) item {
                    Text("Showing the beginning of this file.", measure.padding(bottom = 12.dp), color = palette.secondary)
                }
                if (sections.isEmpty()) item { Text("This file has no readable text.", measure, color = palette.secondary) }
                itemsIndexed(sections, key = { _, section -> section.first }) { _, section ->
                    val styled = remember(content, section, matches, selected, palette) {
                        buildAnnotatedString {
                            append(content.substring(section.first, section.last + 1))
                            highlightTextMatches(section, matches, selected, palette)
                        }
                    }
                    Text(styled, modifier = measure, style = bodyStyle, color = palette.text)
                }
            }
        }
    }
}

@Composable
internal fun TextFindBar(
    search: TextFieldState,
    result: String?,
    hasPrevious: Boolean,
    hasNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    autoFocus: Boolean = false,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(autoFocus) {
        if (autoFocus) focus.requestFocus()
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            state = search,
            modifier = Modifier.weight(1f).focusRequester(focus),
            lineLimits = TextFieldLineLimits.SingleLine,
            label = { Text("Find in file") },
            trailingIcon = { if (result != null) Text(result, Modifier.padding(horizontal = 8.dp)) },
        )
        IconButton(onClick = onPrevious, enabled = hasPrevious) { Icon(EzIcons.ChevronUp, "Previous result") }
        IconButton(onClick = onNext, enabled = hasNext) { Icon(EzIcons.ChevronDown, "Next result") }
        IconButton(onClick = onClose) { Icon(EzIcons.Close, "Close search") }
    }
}

internal const val MAX_HITS = 5_000

internal fun textMatches(content: String, query: String): List<IntRange> {
    if (query.isBlank()) return emptyList()
    return buildList {
        var start = 0
        while (size < MAX_HITS) {
            val offset = content.indexOf(query, start, ignoreCase = true)
            if (offset < 0) break
            start = offset + query.length
            add(offset until start)
        }
    }
}

internal fun AnnotatedString.Builder.highlightTextMatches(
    section: IntRange,
    matches: List<IntRange>,
    selected: IntRange?,
    palette: ReaderColors,
) {
    if (section.isEmpty()) return
    val start = matches.binarySearch { it.last.compareTo(section.first) }
    val first = if (start >= 0) start else -start - 1
    for (index in first until matches.size) {
        val match = matches[index]
        if (match.first > section.last) break
        val active = match == selected
        addStyle(
            SpanStyle(
                background = if (active) palette.currentMatch else palette.match,
                color = if (active || !palette.dark) palette.matchText else palette.text,
            ),
            maxOf(section.first, match.first) - section.first,
            minOf(section.last, match.last) - section.first + 1,
        )
    }
}

private fun textSections(content: String): List<IntRange> = buildList {
    var start = 0
    while (start < content.length) {
        val limit = minOf(start + 1_024, content.length)
        var end = if (limit == content.length) limit else content.lastIndexOf('\n', limit - 1) + 1
        if (end <= start) end = limit
        if (end < content.length && content[end - 1].isHighSurrogate()) end--
        add(start until end)
        start = end
    }
}
