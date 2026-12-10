package com.xfiles.feature.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xfiles.design.EzChip
import com.xfiles.design.EzColors
import com.xfiles.design.EzTextButton
import com.xfiles.feedback.FeedbackResult
import com.xfiles.feedback.ReplyProblem

/**
 * Reports the reply shown above it. Nothing is sent until Send is tapped, and the words go along only when
 * the user ticks the box, because a reply can quote their files.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReportReply(
    sending: Boolean,
    result: FeedbackResult?,
    onSend: (problem: ReplyProblem, includeWords: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    var problem by remember { mutableStateOf<ReplyProblem?>(null) }
    var includeWords by remember { mutableStateOf(false) }
    val done = when (result) {
        FeedbackResult.Sent -> "Thank you. Your report was sent."
        FeedbackResult.Queued -> "Saved on this phone. It will be sent when you are back online."
        is FeedbackResult.Failed, null -> null
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (done != null) {
            Notice(done)
            EzTextButton("Done", onClose)
            return@Column
        }
        Text(
            "What is wrong with this reply?",
            Modifier.semantics { heading() },
            color = EzColors.Text,
            style = MaterialTheme.typography.titleSmall,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ReplyProblem.entries.forEach { option ->
                EzChip(option.label, selected = problem == option, onClick = { if (!sending) problem = option })
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(includeWords, enabled = !sending, role = Role.Checkbox) { includeWords = it },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = includeWords, onCheckedChange = null)
            Spacer(Modifier.width(8.dp))
            Text("Include my request and Fily’s reply", color = EzColors.Text, style = MaterialTheme.typography.bodyLarge)
        }
        Text(
            if (includeWords) {
                "The words above will be sent to the Xfiles team via Google Firebase. They may contain text from your files."
            } else {
                "Only the problem you pick and Fily’s model name will be sent to the Xfiles team via Google Firebase."
            },
            color = EzColors.TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        if (result is FeedbackResult.Failed) Notice(result.reason, error = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EzTextButton(
                if (sending) "Sending…" else "Send report",
                { problem?.let { onSend(it, includeWords) } },
                enabled = problem != null && !sending,
                color = if (problem != null && !sending) EzColors.Accent else EzColors.TextSecondary,
            )
            EzTextButton("Cancel", onClose, enabled = !sending)
        }
    }
}

@Composable
private fun Notice(text: String, error: Boolean = false) {
    Text(
        text,
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = if (error) MaterialTheme.colorScheme.error else EzColors.Text,
        style = MaterialTheme.typography.bodyMedium,
    )
}
