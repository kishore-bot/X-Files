package com.xfiles.fily

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json

/**
 * What the user told Fily to remember, in their own words, on this phone only. Nothing is remembered
 * unless they ask, and Settings shows every note.
 */
class FilyMemory(private val storage: FilyPreferences) {
    private val state = MutableStateFlow(load())
    val notes: StateFlow<List<String>> = state.asStateFlow()

    /** False when the list is full. */
    fun add(note: String): Boolean {
        val clean = note.replace(Regex("""\s+"""), " ").trim().take(MAX_CHARS)
        if (clean.isEmpty()) return false
        if (state.value.size >= MAX_NOTES && state.value.none { it.equals(clean, ignoreCase = true) }) return false
        change { list -> list.filterNot { it.equals(clean, ignoreCase = true) } + clean }
        return true
    }

    fun remove(note: String) = change { it - note }

    fun clear() = change { emptyList() }

    /** The notes holding every content word of [request], newest first; none when it has no content words. */
    fun about(request: String): List<String> {
        val wanted = FilyAnswers.terms(request)
        if (wanted.isEmpty()) return emptyList()
        return state.value.filter { note -> FilyAnswers.terms(note).containsAll(wanted) }.reversed()
    }

    private fun change(edit: (List<String>) -> List<String>) {
        state.update(edit)
        storage.put(KEY, Json.encodeToString(state.value))
    }

    private fun load(): List<String> =
        storage.get(KEY)?.let { saved -> runCatching { Json.decodeFromString<List<String>>(saved) }.getOrNull() }.orEmpty()

    private companion object {
        const val KEY = "memory_v1"
        const val MAX_NOTES = 100
        const val MAX_CHARS = 300
    }
}
