package com.xfiles.feature.reader

import com.xfiles.design.glassCard
import com.xfiles.design.EzShapes
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import com.xfiles.design.EzIcons

@Composable
internal fun PdfFindBar(state: PdfFindState, onQuery: (String) -> Unit, onMove: (Int) -> Unit, onClose: () -> Unit) {
    val text = rememberTextFieldState()
    val query = text.text.toString().trim()
    SideEffect(query) { onQuery(query.take(256)) }
    val found = query.isNotBlank() && !state.loading && !state.error && state.query == query.take(256)

    Row(Modifier.fillMaxWidth().glassCard(EzShapes.Pill).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            state = text,
            modifier = Modifier.weight(1f).semantics { contentDescription = "Find in PDF" },
            lineLimits = TextFieldLineLimits.SingleLine,
            placeholder = { Text("Find in PDF") },
            leadingIcon = { Icon(EzIcons.Search, null) },
            suffix = {
                if (found) {
                    Text(
                        if (state.matches.isEmpty()) "No matches" else "${state.selected + 1} / ${state.matches.size}${if (state.truncated) "+" else ""}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
            ),
        )
        IconButton(onClick = { onMove(-1) }, enabled = state.selected > 0) {
            Icon(EzIcons.ChevronUp, "Previous match")
        }
        IconButton(onClick = { onMove(1) }, enabled = state.selected + 1 in state.matches.indices) {
            Icon(EzIcons.ChevronDown, "Next match")
        }
        IconButton(onClick = onClose) { Icon(EzIcons.Close, "Close PDF search") }
    }
    when {
        query.isBlank() -> Unit
        state.loading || state.query != query.take(256) -> LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error -> Text("Could not search this PDF.", color = MaterialTheme.colorScheme.error)
    }
}
