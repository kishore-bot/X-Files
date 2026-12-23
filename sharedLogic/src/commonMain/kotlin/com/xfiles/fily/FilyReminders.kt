package com.xfiles.fily

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One date the user asked to be reminded about. [day] is days since 1970-01-01. */
@Serializable
data class Reminder(
    val documentId: String,
    val name: String,
    val day: Long,
    val kind: ExpiryKind,
    /** The last notice shown, or already past when it was set: 30, 7, 1 or 0 days before. Null before the first. */
    val noticed: Int? = null,
) {
    val id: String get() = "$day|$documentId"
}

/** The user's reminders, on this phone only. Every reminder in it was confirmed by the user. */
class FilyReminders(private val storage: FilyPreferences) {
    private val state = MutableStateFlow(load())
    val all: StateFlow<List<Reminder>> = state.asStateFlow()

    /** Adds a reminder; the notices whose time has already passed are not sent late. */
    fun add(documentId: String, name: String, day: Long, kind: ExpiryKind, today: Long) = change { list ->
        val added = Reminder(documentId, name, day, kind, noticed = stage(day - today))
        (list.filterNot { it.id == added.id } + added).sortedBy(Reminder::day).takeLast(MAX_REMINDERS)
    }

    fun remove(id: String) = change { list -> list.filterNot { it.id == id } }

    fun clear() = change { emptyList() }

    /** Reminders that reached 30, 7 or 1 days before, or the day itself, since their last notice. */
    fun dueNotices(today: Long): List<Reminder> = state.value.filter { reminder ->
        val stage = stage(reminder.day - today)
        stage != null && stage != reminder.noticed
    }

    /** Records the notices as shown, so each stage is shown once. */
    fun markNoticed(shown: List<Reminder>, today: Long) {
        val ids = shown.map(Reminder::id).toSet()
        change { list -> list.map { if (it.id in ids) it.copy(noticed = stage(it.day - today)) else it } }
    }

    private fun stage(daysLeft: Long): Int? = if (daysLeft <= 0) 0 else STAGES.firstOrNull { daysLeft <= it }

    private fun change(edit: (List<Reminder>) -> List<Reminder>) {
        state.update(edit)
        storage.put(KEY, Json.encodeToString(state.value))
    }

    private fun load(): List<Reminder> =
        storage.get(KEY)?.let { saved -> runCatching { Json.decodeFromString<List<Reminder>>(saved) }.getOrNull() }.orEmpty()

    private companion object {
        const val KEY = "reminders_v1"
        const val MAX_REMINDERS = 200
        val STAGES = listOf(1, 7, 30)
    }
}
