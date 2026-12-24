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

/** A calculation written in a thought ("3,200 - 1,850 = 450"), worked out again by the app. */
internal data class CheckedSum(val stated: String, val correct: String)

internal object ThoughtSums {
    private const val CURRENCY = """(?:(?:rs\.?|inr|aed|eur|usd|gbp|₹|\$|€|£)\s*)?"""
    private const val FIGURE = """\d[\d,]*(?:\.\d+)?"""
    private val sum = Regex(
        """(?<![\d.,])$CURRENCY($FIGURE(?:\s+[+\-−–]\s+$CURRENCY$FIGURE)+)\s*=\s*$CURRENCY($FIGURE)""",
        RegexOption.IGNORE_CASE,
    )
    private val figure = Regex(FIGURE)
    private val sign = Regex("""\s([+\-−–])\s""")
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

    /** The additions and subtractions in [thought] whose every operand is in [known], the file's own numbers. */
    fun find(thought: String, known: Set<String>): List<CheckedSum> = sum.findAll(thought).mapNotNull { match ->
        val operands = figure.findAll(match.groupValues[1]).map { it.value.trimEnd(',') }.toList()
        val signs = sign.findAll(match.groupValues[1]).map { it.groupValues[1] }.toList()
        val stated = match.groupValues[2].trimEnd(',')
        if (operands.size != signs.size + 1 || operands.any { canonical(it) !in known }) return@mapNotNull null
        var total = scaled(operands.first()) ?: return@mapNotNull null
        for ((index, symbol) in signs.withIndex()) {
            val next = scaled(operands[index + 1]) ?: return@mapNotNull null
            total += if (symbol == "+") next else -next
        }
        if (total < 0) total = -total
        CheckedSum(stated, if (scaled(stated) == total) stated else written(total, stated, operands.any(lakhs::containsMatchIn)))
    }.toList()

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
