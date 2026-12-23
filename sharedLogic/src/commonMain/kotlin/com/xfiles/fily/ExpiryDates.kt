package com.xfiles.fily

enum class ExpiryKind(val verb: String) { Expires("expires"), Due("is due") }

/**
 * A date a document says it ends or is due on. [sentence] is the text it was read from. [ambiguous] marks a
 * numeric date that could also be month-first (03/04/2027), which the user has to check.
 */
data class ExpiryFound(
    val day: Long, val kind: ExpiryKind, val sentence: String, val page: Int?, val ambiguous: Boolean, val written: String,
)

/**
 * Finds expiry and due dates by rules. A date counts only next to words such as "valid until": an ID also
 * prints issue and birth dates, and a reminder for the wrong one is worse than none. So a layout this can't
 * read for sure gives nothing. English labels only.
 */
internal object ExpiryDates {
    private const val MONTH = """(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"""
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val monthNames = listOf(
        "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December",
    )

    private val dayMonthYear = Regex("""(?<![\w/.-])(\d{1,2})(?:st|nd|rd|th)?(?:\s+of)?[\s-]+$MONTH\.?,?[\s-]+(\d{4})(?!\d)""", RegexOption.IGNORE_CASE)
    private val monthDayYear = Regex("""\b$MONTH\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(\d{4})(?!\d)""", RegexOption.IGNORE_CASE)
    private val isoPattern = Regex("""(?<![\w/.-])(\d{4})-(\d{2})-(\d{2})(?!\d)""")
    private val numeric = Regex("""(?<![\w/.])(?<!(?<!\d{4})-)(\d{1,2})([/.-])(\d{1,2})\2(\d{4}|\d{2})(?![\d/])""")
    private val monthYear = Regex("""(?<!\d[\s-])\b$MONTH\.?,?[\s-]+(\d{4})(?!\d)""", RegexOption.IGNORE_CASE)

    private val expires = Regex(
        """\b(?:date of expiry|expiry date|expiration date|expiry|expiration|expires?|expiring|valid(?:ity)? (?:until|till|thru|through|up ?to)|validity|use by|best before)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val due = Regex("""\b(?:payment due(?: date)?|due date|due (?:on|by)|pay(?:able)? (?:by|before)|renew(?:al)?(?: date| due)?(?: by| before| on)?|last date)\b""", RegexOption.IGNORE_CASE)
    /** Labels of dates that aren't expiries; one between a cue and a date means the date isn't the cue's. */
    private val otherLabel = Regex(
        """\b(?:date of (?:issue|birth|joining)|issue date|issued(?: on)?|birth|dob|born|valid from|start(?:s|ing)?(?: date)?|effective(?: date| from)?|(?:bill|invoice|statement|order|purchase) date)\b""",
        RegexOption.IGNORE_CASE,
    )
    /** "Valid from 1 May 2026 to 30 April 2027": the second date. */
    private val range = Regex("""\bvalid(?:ity)?(?: period)?\s*:?\s*from\b""", RegexOption.IGNORE_CASE)

    /** "Expires 1 year from 3 May 2026": the date is where the count starts, not the expiry. */
    private val relative = Regex("""\b(?:from|after|within|since)\b""", RegexOption.IGNORE_CASE)
    private val rangeSign = Regex("""^\s*(?:-|–|—|to|till|until)\s*(?=\d|\w{3,9}\.? \d)""", RegexOption.IGNORE_CASE)
    private val endsWithLabel = Regex(otherLabel.pattern + """[\s:|,/]*$""", RegexOption.IGNORE_CASE)

    private data class Written(val day: Long, val start: Int, val end: Int, val ambiguous: Boolean, val text: String)

    /** The dates in [passages], still-ahead ones first and soonest first, without repeats. */
    fun find(passages: List<FilyPassage>, today: Long): List<ExpiryFound> {
        val found = passages.flatMap(::inPassage).distinctBy { it.day }
        return found.filter { it.day >= today }.sortedBy { it.day } + found.filter { it.day < today }.sortedByDescending { it.day }
    }

    private fun inPassage(passage: FilyPassage): List<ExpiryFound> {
        val text = passage.text
        val dates = datesIn(text)
        if (dates.isEmpty()) return emptyList()
        val cues = expires.findAll(text).map { it to ExpiryKind.Expires } + due.findAll(text).map { it to ExpiryKind.Due }
        val labelled = cues.mapNotNull { (cue, kind) ->
            val from = cue.range.last + 1
            // "Date of issue  Date of expiry" over two values: the labels just before this one own the first dates.
            val waiting = labelsJustBefore(text, cue.range.first)
            val after = dates.filter { it.start >= from && it.start - from <= REACH * (waiting + 1) }
            val first = after.getOrNull(waiting) ?: return@mapNotNull null
            val between = text.substring(from, first.start)
            if (otherLabel.containsMatchIn(between) || relative.containsMatchIn(between)) return@mapNotNull null
            // "Validity: 1 May 2026 to 30 April 2027": the end of the range, or nothing when its end can't be read.
            val span = rangeSign.find(text.substring(first.end))
            val date = if (span == null) first else dates.firstOrNull { it.start == first.end + span.range.last + 1 } ?: return@mapNotNull null
            found(passage, cue.range.first, date, kind)
        }
        val ranges = range.findAll(text).mapNotNull { cue ->
            val after = dates.filter { it.start > cue.range.last && it.start - cue.range.last <= REACH * 2 }
            val start = after.firstOrNull() ?: return@mapNotNull null
            val span = rangeSign.find(text.substring(start.end)) ?: return@mapNotNull null
            after.firstOrNull { it.start == start.end + span.range.last + 1 }?.let { found(passage, cue.range.first, it, ExpiryKind.Expires) }
        }
        return (labelled + ranges).toList()
    }

    private fun labelsJustBefore(text: String, end: Int): Int {
        var before = text.substring((end - HEADER_REACH).coerceAtLeast(0), end)
        var count = 0
        while (true) {
            val label = endsWithLabel.find(before) ?: return count
            before = before.substring(0, label.range.first)
            count++
        }
    }

    private fun found(passage: FilyPassage, start: Int, date: Written, kind: ExpiryKind) = ExpiryFound(
        date.day, kind, passage.text.substring(start, date.end).replace(Regex("""\s+"""), " ").trim(), passage.page, date.ambiguous, date.text,
    )

    private fun datesIn(text: String): List<Written> {
        val all = ArrayList<Written>()
        fun add(match: MatchResult, year: Int, month: Int, day: Int, ambiguous: Boolean = false) {
            epochDay(year, month, day)?.let { all += Written(it, match.range.first, match.range.last + 1, ambiguous, match.value) }
        }
        for (m in dayMonthYear.findAll(text)) add(m, m.int(3), month(m.groupValues[2]), m.int(1))
        for (m in monthDayYear.findAll(text)) add(m, m.int(3), month(m.groupValues[1]), m.int(2))
        for (m in isoPattern.findAll(text)) add(m, m.int(1), m.int(2), m.int(3))
        for (m in numeric.findAll(text)) {
            val first = m.int(1)
            val second = m.int(3)
            val year = m.int(4).let { if (it < 100) 2000 + it else it }
            // Day first, unless only month-first can be a date.
            if (second > 12) add(m, year, first, second)
            else add(m, year, second, first, ambiguous = first <= 12 && first != second)
        }
        // "Valid thru March 2027" lasts to the end of the month.
        for (m in monthYear.findAll(text)) {
            val named = month(m.groupValues[1])
            (31 downTo 28).firstNotNullOfOrNull { epochDay(m.int(2), named, it) }
                ?.let { all += Written(it, m.range.first, m.range.last + 1, false, m.value) }
        }
        // "3 April 2027" also contains "April 2027": keep the match that starts first, then the longest.
        val kept = ArrayList<Written>()
        for (date in all.sortedWith(compareBy<Written> { it.start }.thenByDescending { it.end })) {
            if (kept.isEmpty() || date.start >= kept.last().end) kept += date
        }
        return kept
    }

    private fun MatchResult.int(group: Int): Int = groupValues[group].toInt()
    private fun month(name: String): Int = months.indexOf(name.take(3).lowercase()) + 1

    /** Days since 1970-01-01, or null when there is no such date (31 April). */
    fun epochDay(year: Int, month: Int, day: Int): Long? {
        val text = "${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"
        return epochDay(text)
    }

    fun epochDay(iso: String): Long? {
        val millis = parseIsoDate(iso) ?: return null
        return if (isoDate(millis) == iso) millis / DAY_MS else null
    }

    fun iso(day: Long): String = isoDate(day * DAY_MS)

    /** "3 April 2027". */
    fun spoken(day: Long): String {
        val (year, month, date) = iso(day).split('-').map(String::toInt)
        return "$date ${monthNames[month - 1]} $year"
    }

    private const val DAY_MS = 86_400_000L
    /** How far after its label a date may stand, in characters. */
    private const val REACH = 60
    private const val HEADER_REACH = 80
}

/** "3 April 2027", for screens. */
fun spokenDay(day: Long): String = ExpiryDates.spoken(day)
