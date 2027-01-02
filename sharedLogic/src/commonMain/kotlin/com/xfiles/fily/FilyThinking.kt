package com.xfiles.fily

import kotlin.math.abs

/**
 * A short thought before the answer, for document questions a small model gets wrong when it answers at
 * once: comparisons, sums, "why" and "how", and two facts in one question. The prompt opens the thought, and
 * the model finishes it and writes its usual JSON in one generation, so the document is read only once.
 * The thought is never shown, spoken, remembered or logged; [Grounding] uses it to check the arithmetic.
 */
internal object FilyThinking {
    data class Thought(val thought: String, val answer: String)

    /**
     * Ends the prompt. The model was trained with this given, not written: spelling the tag itself, it picks
     * other tokens for it and thinks worse (105 instead of 113 right on the held-out questions).
     */
    const val OPENING = "<think>\n"
    private const val CLOSE = "</think>"

    private val worthThinking = listOf(
        """\b(why|difference|differ|compared?|than|combined|combining|altogether|together|remaining|left over|between|sum of|increased?|decreased?|calculate|both)\b""",
        """\bhow (much|many) (more|less|fewer|higher|lower|longer|extra|bigger|total)\b""",
        // "How do I pay", not "how much", which the exact-answer rules find on their own.
        """\bhow (?!(much|many|big|old|long|far)\b)\w+""",
        """\b(who|what|which|where|when)\b.*\band\b.*\b(who|what|which|where|when|whose|his|her|the|their)\b""",
        """\btotal\b.*\band\b""",
        // "What do I pay for 3 nights" is a multiplication.
        """\bfor (all |the )?(\d+|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve) """ +
            """(nights|days|weeks|months|years|people|persons|adults|guests|passengers|units|items|tickets|copies)\b""",
    ).map(::Regex)

    fun suits(question: String): Boolean {
        val text = question.lowercase()
        return worthThinking.any { it.containsMatchIn(text) }
    }

    /** Null when the thought was cut off or the answer after it is not whole; the caller then asks for a direct answer. */
    fun split(raw: String): Thought? {
        val text = raw.trim()
        val end = text.indexOf(CLOSE)
        if (end == -1) return null
        val answer = text.substring(end + CLOSE.length).trim()
        if (!answer.startsWith("{") || !answer.endsWith("}")) return null
        return Thought(text.substring(0, end).trim(), answer)
    }
}

/**
 * A calculation written in a thought ("3,200 - 1,850 = 450"), worked out again by the app. [asked] are the
 * figures in it that the file doesn't state as digits, such as the 3 in "for 3 nights".
 */
internal data class CheckedSum(val stated: String, val correct: String, val asked: Set<String> = emptySet())

/** Fily's calculator: it works out +, -, ×, ÷ and % exactly, which a small model does unreliably. */
internal object ThoughtSums {
    private const val CURRENCY = """(?:(?:rs\.?|inr|aed|eur|usd|gbp|sgd|aud|cad|₹|s?\$|€|£)\s*)?"""
    private const val FIGURE = """\d[\d,]*(?:\.\d+)?"""
    private const val UNIT = "(?:kg|km|gb|mb|gw|mw|kwh|kw|cm|mm|ml|g|m|l|litres?|liters?|units?|days?|nights?|hours?|hrs?|" +
        "minutes?|mins?|weeks?|months?|years?|points?|marks?|items?|people|persons?|passengers?|tablets?|" +
        "rupees|dollars|euros|pounds|million|lakhs?|crores?)"
    private const val TERM = """$CURRENCY$FIGURE(?:\s?%|\s?$UNIT\b)?"""
    /** "5-10" is a range and "12/05" a date, so these signs need a space on both sides. */
    private const val SIGN = """(?:\s+[+\-−–x/]\s+|\s*[×*÷]\s*)"""
    private val sum = Regex("""(?<![\d.,/])($TERM(?:$SIGN$TERM)+)\s*=\s*$CURRENCY($FIGURE)""", RegexOption.IGNORE_CASE)
    private val term = Regex("""$CURRENCY($FIGURE)(?:\s?(%)|\s?($UNIT)\b)?""", RegexOption.IGNORE_CASE)
    private val sign = Regex("""\s*([+\-−–x/×*÷])\s*""", RegexOption.IGNORE_CASE)
    private val word = Regex("[a-z]+")
    private val yearly = Regex("""\b(year|yearly|annual\w*)\b""")
    private val countWords = mapOf(
        "two" to "2", "twice" to "2", "three" to "3", "four" to "4", "five" to "5", "six" to "6", "seven" to "7",
        "eight" to "8", "nine" to "9", "ten" to "10", "eleven" to "11", "twelve" to "12",
    )
    private val plain = Regex("""\d+(?:\.\d{1,4})?""")
    private val decimal = Regex("""\d+\.\d+""")
    private val lakhs = Regex("""^\d{1,2}(,\d\d)+,\d{3}""")
    /** Four decimal places, held as a whole number so money adds up exactly. */
    private const val SCALE = 10_000L

    /** One spelling per value: "1,500.00" and "1500" are both "1500". */
    fun canonical(number: String): String {
        val plain = number.replace(",", "")
        return if (decimal.matches(plain)) plain.trimEnd('0').trimEnd('.') else plain
    }

    /**
     * How often something may be counted in a multiplication or division: the figures of the [question], and the
     * small numbers that it or the file spells out ("three nights").
     */
    fun counts(question: String, file: String): Set<String> = buildSet {
        val asked = question.lowercase()
        Regex(FIGURE).findAll(asked).mapTo(this) { canonical(it.value.trimEnd(',')) }
        for (text in listOf(asked, file.lowercase())) word.findAll(text).mapNotNullTo(this) { countWords[it.value] }
        if (yearly.containsMatchIn(asked)) add("12")
    }

    /**
     * The calculations in [thought] whose figures are in [known], the file's own numbers, or come from an earlier
     * calculation there. A multiplication or division may also use [counts], next to a figure of the file.
     */
    fun find(thought: String, known: Set<String>, counts: Set<String> = emptySet()): List<CheckedSum> {
        val worked = mutableMapOf<String, Long>()
        return sum.findAll(thought).mapNotNull { match ->
            val (terms, signs) = parts(match.groupValues[1]) ?: return@mapNotNull null
            val scales = signs.any { it == '*' || it == '/' }
            // "2 hours - 30 minutes" has no plain result.
            if (!scales && terms.mapNotNull { it.unit }.distinct().size > 1) return@mapNotNull null
            val asked = mutableSetOf<String>()
            val values = terms.map { term ->
                val name = canonical(term.figure)
                val value = when {
                    name in known -> scaled(term.figure)
                    name in worked -> worked[name]
                    scales && name in counts -> scaled(term.figure).also { asked += name }
                    else -> null
                } ?: return@mapNotNull null
                if (term.percent && scales) value / 100 else value
            }
            if (terms.all { canonical(it.figure) in asked }) return@mapNotNull null
            val total = abs(result(values, signs) ?: return@mapNotNull null)
            val stated = match.groupValues[2].trimEnd(',')
            val given = scaled(stated) ?: return@mapNotNull null
            val places = stated.substringAfter('.', "").length
            val correct = when {
                given == total || scales && given == rounded(total, places) -> stated
                else -> written(if (scales) rounded(total, 2) else total, stated, terms.any { lakhs.containsMatchIn(it.figure) })
            }
            // Later calculations go on with the right result, also when the thought goes on with a wrong one.
            val value = scaled(correct) ?: return@mapNotNull null
            worked[canonical(stated)] = value
            worked[canonical(correct)] = value
            CheckedSum(stated, correct, asked)
        }.toList()
    }

    private class Term(val figure: String, val percent: Boolean, val unit: String?)

    private fun parts(expression: String): Pair<List<Term>, List<Char>>? {
        val terms = mutableListOf<Term>()
        val signs = mutableListOf<Char>()
        var at = 0
        while (true) {
            val next = term.matchAt(expression, at) ?: return null
            val unit = next.groupValues[3].lowercase().trimEnd('s').ifEmpty { null }
            terms += Term(next.groupValues[1].trimEnd(','), next.groupValues[2].isNotEmpty(), unit)
            at = next.range.last + 1
            if (at >= expression.length) return terms to signs
            val symbol = sign.matchAt(expression, at) ?: return null
            signs += when (symbol.groupValues[1].single()) {
                '+' -> '+'
                'x', 'X', '×', '*' -> '*'
                '/', '÷' -> '/'
                else -> '-'
            }
            at = symbol.range.last + 1
        }
    }

    /** Multiplies and divides first, as usual. Null when a number would not fit. */
    private fun result(values: List<Long>, signs: List<Char>): Long? {
        var total = 0L
        var part = values.first()
        for ((index, symbol) in signs.withIndex()) {
            val next = values[index + 1]
            part = when (symbol) {
                '*' -> if (next != 0L && abs(part) > (Long.MAX_VALUE - SCALE) / next) return null else divided(part * next, SCALE)
                '/' -> if (next == 0L || abs(part) > Long.MAX_VALUE / SCALE / 2) return null else divided(part * SCALE, next)
                else -> {
                    total += part
                    if (symbol == '+') next else -next
                }
            }
        }
        return total + part
    }

    /** To the nearest whole number, halves away from zero. */
    private fun divided(value: Long, by: Long): Long = if (value < 0) -((-value + by / 2) / by) else (value + by / 2) / by

    private fun rounded(value: Long, places: Int): Long {
        var step = SCALE
        repeat(minOf(places, 4)) { step /= 10 }
        return divided(value, step) * step
    }

    /**
     * The figures in [stated] that aren't in [known] but are the sum or the difference of two that are. Single
     * digits are left out: they add up to each other too easily.
     */
    fun among(stated: Set<String>, known: Set<String>): Set<String> {
        val figures = stated.filter(plain::matches).mapNotNull { number -> scaled(number)?.let { number to it } }
        val operands = figures.filter { (number, value) -> number in known && value >= 10 * SCALE }.map { it.second }
        return figures.filter { (number, value) ->
            number !in known && operands.indices.any { first ->
                (first + 1..operands.lastIndex).any { second ->
                    value == operands[first] + operands[second] || value == abs(operands[first] - operands[second])
                }
            }
        }.map { it.first }.toSet()
    }

    private fun scaled(number: String): Long? {
        val plain = number.replace(",", "")
        val whole = plain.substringBefore('.')
        val part = plain.substringAfter('.', "")
        if (whole.length > 13 || part.length > 4) return null
        return whole.toLong() * SCALE + part.padEnd(4, '0').toLong()
    }

    /** With the thought's decimals and the file's digit grouping (1,82,500 or 182,500). */
    private fun written(value: Long, stated: String, inLakhs: Boolean): String {
        val whole = (value / SCALE).toString()
        val part = (value % SCALE).toString().padStart(4, '0')
        val places = maxOf(stated.substringAfter('.', "").length, part.trimEnd('0').length)
        val head = whole.dropLast(3)
        val grouped = when {
            head.isEmpty() -> whole
            else -> head.reversed().chunked(if (inLakhs) 2 else 3).joinToString(",").reversed() + "," + whole.takeLast(3)
        }
        return if (places == 0) grouped else grouped + "." + part.take(places)
    }
}
