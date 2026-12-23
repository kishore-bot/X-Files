package com.xfiles.fily

/** The file on screen, as the app knows it. */
internal data class OpenFile(val documentId: String, val name: String)

/**
 * Reminders and notes: requests about the user's own things, answered by rules, so they work the same with
 * any model and before one is downloaded. A date found in a file becomes a reminder only after the user has
 * seen it and said yes.
 */
class FilyPersonal(private val memory: FilyMemory, private val reminders: FilyReminders) {
    private data class Offer(val file: OpenFile, val found: ExpiryFound)

    /** Waiting for the user's yes: dates to be reminded of, or something to delete. */
    private var offers: List<Offer> = emptyList()
    private var confirmed: (() -> String)? = null

    fun clear() {
        offers = emptyList()
        confirmed = null
    }

    /** The reply to a request about reminders or notes; null when it is about something else. */
    internal suspend fun answer(
        request: String, open: OpenFile?, today: Long, contentAllowed: Boolean, tools: ToolExecutor, progress: (String) -> Unit,
    ): String? {
        val waiting = offers
        val action = confirmed
        clear()
        if (action != null) {
            val chosen = PersonalRequests.answer(request, 1)
            if (chosen != null) return if (chosen.isEmpty()) "Okay, I kept it." else action()
        }
        if (waiting.isNotEmpty()) {
            val chosen = PersonalRequests.answer(request, waiting.size)
            if (chosen != null) return if (chosen.isEmpty()) "Okay, no reminder set." else set(chosen.map(waiting::get), today)
            if (PersonalRequests.isYes(request)) {
                offers = waiting
                return "Which one? Say its number, or say “all”."
            }
        }
        return when (val asked = PersonalRequests.parse(request)) {
            is PersonalRequest.Remember ->
                if (memory.add(asked.note)) "Okay, I'll remember that. You can see and delete my notes in Settings."
                else "My notes are full. Delete some in Settings first."
            is PersonalRequest.Recall -> recall(asked.about)
            is PersonalRequest.Forget -> forget(asked.about)
            PersonalRequest.SetReminder -> when {
                open == null -> "Open the file first, or say “find expiry dates” and I'll look through your files."
                !contentAllowed -> CONTENT_OFF
                else -> offerFrom(open, today, tools, progress)
            }
            PersonalRequest.OtherReminder -> "I can only remind you about dates in your files, such as when a document expires."
            is PersonalRequest.ListReminders -> list(asked.period, today)
            is PersonalRequest.Expiring -> if (open == null) list(asked.period, today) else null
            is PersonalRequest.CancelReminder -> cancel(asked.about)
            PersonalRequest.FindExpiries -> if (contentAllowed) findInLibrary(today, tools, progress) else CONTENT_OFF
            null -> if (open == null && question.containsMatchIn(request)) {
                noteAnswering(request)?.let { "You told me: “$it”" }
            } else {
                null
            }
        }
    }

    private suspend fun offerFrom(file: OpenFile, today: Long, tools: ToolExecutor, progress: (String) -> Unit): String {
        val name = FilyReplies.spoken(file.name)
        progress("Reading $name…")
        val passages = tools.wholeDocument(tools.alias(file.documentId)) ?: return "I couldn't read the text of $name."
        val found = ExpiryDates.find(passages, today)
        if (found.isEmpty()) return "I couldn't find a clear expiry or due date in $name."
        val ahead = found.filter { it.day >= today }.take(MAX_OFFERS)
        if (ahead.isEmpty()) {
            val last = found.first()
            val past = if (last.kind == ExpiryKind.Expires) "expired" else "was due"
            return "$name $past on ${ExpiryDates.spoken(last.day)}. The file says: “${FilyAnswers.quote(last.sentence)}”${page(last.page)}"
        }
        offers = ahead.map { Offer(file, it) }
        val only = ahead.singleOrNull()
        if (only != null) {
            return "$name ${only.kind.verb} on ${ExpiryDates.spoken(only.day)}. The file says: “${FilyAnswers.quote(only.sentence)}”${page(only.page)}" +
                "${check(only)} Is that right? Say yes and I'll remind you before then."
        }
        return "I found ${ahead.size} dates in $name:" + ahead.mapIndexed { index, date ->
            "\n${index + 1}. ${ExpiryDates.spoken(date.day)}: “${FilyAnswers.quote(date.sentence, 90)}”${page(date.page)}${check(date)}"
        }.joinToString("") + "\nWhich one should I remind you about?"
    }

    private suspend fun findInLibrary(today: Long, tools: ToolExecutor, progress: (String) -> Unit): String {
        progress("Searching your files…")
        val files = SEARCHES.flatMap { tools.contentMatches(it, FILES_PER_SEARCH) }.distinctBy(ListedFile::documentId).take(MAX_FILES)
        val known = reminders.all.value.map(Reminder::id).toSet()
        val found = files.mapNotNull { file ->
            progress("Reading ${FilyReplies.spoken(file.name)}…")
            val passages = tools.wholeDocument(tools.alias(file.documentId)) ?: return@mapNotNull null
            ExpiryDates.find(passages, today).firstOrNull { it.day >= today && "${it.day}|${file.documentId}" !in known }
                ?.let { Offer(OpenFile(file.documentId, file.name), it) }
        }.sortedBy { it.found.day }.take(MAX_OFFERS)
        if (found.isEmpty()) return "I didn't find any new expiry or due dates. I can only search files whose text is indexed."
        offers = found
        val lines = found.mapIndexed { index, offer ->
            "\n${index + 1}. ${FilyReplies.spoken(offer.file.name)} ${offer.found.kind.verb} on ${ExpiryDates.spoken(offer.found.day)}: " +
                "“${FilyAnswers.quote(offer.found.sentence, 90)}”${check(offer.found)}"
        }.joinToString("")
        return if (found.size == 1) "I found 1 date:$lines\nIs that right? Say yes and I'll remind you before then."
        else "I found ${found.size} dates:$lines\nWhich ones should I remind you about? Say a number, or say “all”."
    }

    private fun set(chosen: List<Offer>, today: Long): String {
        chosen.forEach { reminders.add(it.file.documentId, it.file.name, it.found.day, it.found.kind, today) }
        val single = chosen.singleOrNull() ?: return "Done. I'll remind you before each of the ${chosen.size} dates."
        val day = ExpiryDates.spoken(single.found.day)
        return when (val left = single.found.day - today) {
            0L -> "Saved, but that's today, so check it now."
            1L -> "Done. That's tomorrow, so I'll remind you on the day."
            else -> "Done. I'll remind you ${stages(left)} before $day, and on the day."
        }
    }

    private fun stages(left: Long): String = when {
        left > 30 -> "30 days, 7 days and 1 day"
        left > 7 -> "7 days and 1 day"
        else -> "1 day"
    }

    private fun list(period: Period, today: Long): String {
        val all = reminders.all.value
        if (all.isEmpty()) return "You have no reminders yet. Say “find expiry dates” and I'll look through your files."
        val now = ExpiryDates.iso(today)
        val (year, month) = now.split('-').take(2).map(String::toInt)
        val nextMonth = if (month == 12) monthKey(year + 1, 1) else monthKey(year, month + 1)
        val matching = all.filter { it.day >= today }.filter { reminder ->
            val date = ExpiryDates.iso(reminder.day)
            when (period) {
                Period.Any -> true
                Period.Week -> reminder.day - today <= 7
                Period.Soon -> reminder.day - today <= 30
                Period.Month -> date.startsWith(monthKey(year, month))
                Period.NextMonth -> date.startsWith(nextMonth)
                Period.Year -> date.startsWith(now.take(4))
            }
        }
        if (matching.isEmpty()) return "None of your reminders fall in that time."
        val shown = matching.take(MAX_LISTED)
        val more = if (matching.size > shown.size) "\nThe other ${matching.size - shown.size} are in Settings." else ""
        return "From your reminders:" + shown.joinToString("") { "\n• ${FilyReplies.spoken(it.name)} ${it.kind.verb} on ${ExpiryDates.spoken(it.day)}" } + more
    }

    private fun monthKey(year: Int, month: Int) = "${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}"

    private fun cancel(about: String): String {
        val all = reminders.all.value
        if (all.isEmpty()) return "You have no reminders."
        val wanted = FilyAnswers.terms(about)
        val matching = if (wanted.isEmpty()) all else all.filter { FilyAnswers.terms(FilyReplies.spoken(it.name)).containsAll(wanted) }
        val single = matching.singleOrNull()
        return when {
            matching.isEmpty() -> "I don't have a reminder for that."
            single != null -> {
                confirmed = { reminders.remove(single.id); "Deleted the reminder." }
                "Delete the reminder for ${FilyReplies.spoken(single.name)}, ${ExpiryDates.spoken(single.day)}?"
            }
            wanted.isEmpty() -> {
                confirmed = { reminders.clear(); "Deleted all your reminders." }
                "Delete all ${all.size} reminders?"
            }
            else -> "More than one reminder matches. You can delete them in Settings."
        }
    }

    /**
     * The note that answers a question asked without naming the notes. The word that says what is wanted
     * ("number", "file") has to be in the note too: where the passport is kept doesn't answer "what is my passport number?".
     */
    private fun noteAnswering(request: String): String? {
        val asked = wanted.findAll(request.lowercase()).map { it.value.removeSuffix("s") }.toSet()
        return memory.about(request).firstOrNull { note -> asked.all { it in note.lowercase() } }
    }

    private fun recall(about: String): String {
        val notes = if (about.isBlank()) memory.notes.value.reversed() else memory.about(about)
        if (notes.isEmpty()) return if (about.isBlank()) "You haven't asked me to remember anything." else "You haven't told me anything about that."
        val shown = notes.take(MAX_LISTED)
        val more = if (notes.size > shown.size) "\nThe other ${notes.size - shown.size} are in Settings." else ""
        return "You told me:" + shown.joinToString("") { "\n• $it" } + more
    }

    private fun forget(about: String): String {
        val all = memory.notes.value
        if (all.isEmpty()) return "I have no notes to forget."
        if (about.isBlank()) {
            confirmed = { memory.clear(); "Deleted all my notes." }
            return if (all.size == 1) "Delete my one note?" else "Delete all ${all.size} of my notes?"
        }
        val matching = memory.about(about)
        return when (matching.size) {
            0 -> "I don't have a note about that."
            1 -> {
                confirmed = { memory.remove(matching.single()); "Okay, I've forgotten it." }
                "Delete this note? “${matching.single()}”"
            }
            else -> "More than one note matches. You can delete them in Settings."
        }
    }

    private fun check(found: ExpiryFound): String =
        if (found.ambiguous) " I read ${found.written} as day first, so please check it." else ""

    private fun page(page: Int?): String = if (page != null) " (page $page)." else "."

    private companion object {
        val question = Regex("""^\s*(?:hey |okay |ok )?(?:fily[, ]+)?(?:where|what|who|which|when)\b""", RegexOption.IGNORE_CASE)
        val wanted = Regex(
            """\b(?:numbers?|phone|mobile|contact|emails?|dates?|time|deadline|due|amount|total|cost|price|much|many|when|""" +
                """files?|documents?|docs?|pdfs?|pages?|text|says?|said|mentions?|summary|about|points?)\b""",
        )
        /** What the library's text index is asked for; the dates themselves are found by [ExpiryDates]. */
        val SEARCHES = listOf("expiry", "expires", "valid until", "valid till", "due date", "renewal")
        const val FILES_PER_SEARCH = 5
        const val MAX_FILES = 12
        const val MAX_OFFERS = 5
        const val MAX_LISTED = 8
        const val CONTENT_OFF = "I need to read the file for that. Turn on “Access to file contents” in Fily settings first."
    }
}
