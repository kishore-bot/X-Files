package com.xfiles.feature.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xfiles.design.EzControlSheet
import com.xfiles.documents.code.CodeFold
import com.xfiles.documents.code.FoldKind

internal data class CodeLocation(val line: Int, val label: String)

private val declaration = Regex(
    """^(?:(?:public|private|protected|internal|open|abstract|suspend|async|export|default|static|pub(?:\([^)]*\))?|unsafe|final|data|sealed|enum|annotation|override|inline|extern)\s+)*(?:fun|fn|func|def|function|class|interface|object|struct|enum|trait|type|impl|record|protocol|extension|module|namespace)\s+\S""",
)
private val shellDeclaration = Regex("""^(?:function\s+[\w-]+\b|[\w-]+\s*\(\s*\)\s*\{)""")
private val markdownSection = Regex("""^#{1,6}\s+\S""")

/** A local outline from declaration lines, with fold headers as a fallback for other formats. */
internal fun codeOutline(lines: List<String>, language: String, folds: Collection<CodeFold>): List<CodeLocation> {
    val declarations = when (language) {
        "sh", "bash", "zsh" -> shellDeclaration
        "markdown" -> markdownSection
        else -> declaration
    }
    val symbols = lines.mapIndexedNotNull { index, line ->
        val header = line.trimStart()
        if (declarations.containsMatchIn(header)) CodeLocation(index, header.trimEnd()) else null
    }
    return symbols.ifEmpty {
        folds.filter { it.kind == FoldKind.Block }.map { CodeLocation(it.start, lines[it.start].trim()) }
    }
}

@Composable
internal fun CodeOutlineSheet(
    locations: List<CodeLocation>,
    hasFolds: Boolean,
    onJump: (Int) -> Unit,
    onFoldAll: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    EzControlSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 16.dp)) {
            Text("Outline", style = MaterialTheme.typography.titleLarge)
            if (hasFolds) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { onFoldAll(false) }) { Text("Expand all") }
                    TextButton(onClick = { onFoldAll(true) }) { Text("Collapse all") }
                }
            }
            if (locations.isEmpty()) {
                Text("No declarations found.", modifier = Modifier.padding(vertical = 12.dp))
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                    items(locations, key = { it.line }) { location ->
                        HorizontalDivider()
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(role = Role.Button) { onJump(location.line) }
                                .padding(vertical = 13.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(location.label, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("Line ${location.line + 1}", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CodeJumpDialog(line: Int, lineCount: Int, onJump: (Int) -> Unit, onDismiss: () -> Unit) {
    val input = rememberTextFieldState(initialText = (line + 1).toString())
    val target = input.text.toString().trim().toIntOrNull()?.takeIf { it in 1..lineCount }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Go to line") },
        text = {
            OutlinedTextField(
                state = input,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = { Text("Line 1 to $lineCount") },
                isError = input.text.isNotEmpty() && target == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        confirmButton = {
            TextButton(onClick = { target?.let { onJump(it - 1) } }, enabled = target != null) { Text("Go") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
