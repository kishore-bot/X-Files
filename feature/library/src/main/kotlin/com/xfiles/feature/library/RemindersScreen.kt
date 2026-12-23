package com.xfiles.feature.library

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xfiles.design.EzColors
import com.xfiles.design.EzDialog
import com.xfiles.design.EzIcons
import com.xfiles.design.EzListItem
import com.xfiles.design.EzSectionHeader
import com.xfiles.design.EzTopBar
import com.xfiles.design.glassCard
import com.xfiles.fily.ExpiryKind
import com.xfiles.fily.FilyMemory
import com.xfiles.fily.FilyReminders
import com.xfiles.fily.Reminder
import com.xfiles.fily.spokenDay
import java.time.LocalDate

/** Everything Fily keeps for the user: the dates to remind about and the notes, each with a way to delete it. */
@Composable
fun RemindersScreen(reminders: FilyReminders, memory: FilyMemory, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val dates by reminders.all.collectAsStateWithLifecycle()
    val notes by memory.notes.collectAsStateWithLifecycle()
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    var notificationsOn by rememberSaveable { mutableStateOf(true) }
    // Read again on return from the system settings.
    LifecycleResumeEffect(Unit) {
        notificationsOn = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        onPauseOrDispose { }
    }
    BackHandler(onBack = onBack)
    if (confirmClear) {
        EzDialog(
            onDismissRequest = { confirmClear = false },
            title = "Delete everything here?",
            text = "This deletes all your reminders and all of Fily's notes. Your files are not changed.",
            destructive = true,
            confirmText = "Delete all",
            onConfirm = {
                reminders.clear()
                memory.clear()
                confirmClear = false
            },
            dismissText = "Cancel",
        )
    }
    Column(Modifier.fillMaxSize()) {
        EzTopBar("Reminders and notes", onBack)
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!notificationsOn && dates.isNotEmpty()) {
                    item("notifications") {
                        Column(Modifier.fillMaxWidth().glassCard().padding(16.dp)) {
                            Text("Notifications are off, so Xfiles can't remind you.", color = EzColors.Text)
                            TextButton(onClick = {
                                val settings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                try {
                                    context.startActivity(settings)
                                } catch (_: ActivityNotFoundException) {
                                    Toast.makeText(context, "Open your phone's settings to turn them on.", Toast.LENGTH_LONG).show()
                                }
                            }) { Text("Turn on notifications") }
                        }
                    }
                }
                item("reminders-title") { EzSectionHeader("Reminders") }
                if (dates.isEmpty()) {
                    item("no-reminders") { Hint("Open a file and ask Fily “remind me before this expires”, or ask it to “find expiry dates”.") }
                }
                items(dates, key = { "reminder:${it.id}" }) { reminder ->
                    Box(Modifier.glassCard()) {
                        EzListItem(
                            title = reminder.name,
                            supporting = reminder.summary(),
                            icon = EzIcons.History,
                            trailing = { DeleteButton("Delete the reminder for ${reminder.name}") { reminders.remove(reminder.id) } },
                            onClick = { onOpen(reminder.documentId) },
                        )
                    }
                }
                item("notes-title") { EzSectionHeader("What Fily remembers") }
                if (notes.isEmpty()) {
                    item("no-notes") { Hint("Tell Fily something to keep, such as “remember my passport is in the blue folder”.") }
                }
                items(notes, key = { "note:$it" }) { note ->
                    // A plain row: a note can be longer than a list item's two lines.
                    Row(Modifier.fillMaxWidth().glassCard().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(note, Modifier.weight(1f).padding(vertical = 12.dp), color = EzColors.Text)
                        DeleteButton("Delete the note $note") { memory.remove(note) }
                    }
                }
                if (dates.isNotEmpty() || notes.isNotEmpty()) {
                    item("clear") { TextButton(onClick = { confirmClear = true }) { Text("Delete all") } }
                }
                item("privacy") { Hint("Kept only on this phone. Uninstalling Xfiles deletes them.") }
            }
        }
    }
}

private fun Reminder.summary(): String {
    val left = day - LocalDate.now().toEpochDay()
    val verb = when {
        kind == ExpiryKind.Expires -> if (left < 0) "Expired" else "Expires"
        else -> if (left < 0) "Was due" else "Due"
    }
    val distance = when {
        left == 0L -> " (today)"
        left == 1L -> " (tomorrow)"
        left > 1L -> " (in $left days)"
        else -> ""
    }
    return "$verb ${spokenDay(day)}$distance"
}

@Composable
private fun Hint(text: String) {
    Text(text, color = EzColors.TextSecondary, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun DeleteButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = label }) { Text("Delete") }
}
