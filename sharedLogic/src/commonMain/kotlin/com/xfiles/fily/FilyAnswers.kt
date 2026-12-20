package com.xfiles.fily

import kotlin.math.ln

/** What a question asks for, decided by rules before any model runs. */
internal enum class AnswerKind { When, HowMuch, Contact, Summary, Other }

/** An exact answer found in a document: the [value] ("12 March 2026"), the sentence it came from, and its page. */
internal data class FilyFact(val value: String, val sentence: String, val page: Int?)

/** One sentence chosen as a key point, with its page. */
internal data class KeyPoint(val text: String, val page: Int?)

/**
 * The answer engine around the small model. A small model is good at wording and weak at finding a date in
 * a page of text, so the finding is done here, deterministically: the question's kind is classified, the
 * passages' sentences are ranked against it, and dates, amounts or contacts are pulled out with patterns.
 * Summaries are extractive (TextRank-style centrality over sentences), so they only say what the file says.
 */
internal object FilyAnswers {
    private val summary = Regex(
        """\b(summar\w*|sum (it |this )?up|key points|main points|overview|gist|tl;?dr|explain|what('s| is) (it|(this|that|the)( (file|document|doc|pdf))?) about|what does (it|(this|that|the)( (file|document|doc|pdf))?) (say|cover|talk about))\b""",
    )
    private val whenAsked = Regex("""^(when|what time|what date|which date|by when|until when|till when)\b|\b(what|which) (is the )?(date|deadline|due date|time)\b|\b(deadline|due date|expiry|expires?|expiration|start date|end date)\b""")
    private val howMuch = Regex("""\bhow much\b|\b(cost|costs|price|amount|total|fees?|salary|ctc|balance|bill|charges?|rent|paid|pay)\b""")
    private val contactAsked = Regex("""\b(e-?mail|email address|phone|mobile|contact|call|whatsapp|phone number|mobile number|contact number)\b""")
    private val emailAsked = Regex("""\be-?mail\b""")

    private const val MONTH = """(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"""
    private val dates = listOf(
        Regex("""\b\d{1,2}(?:st|nd|rd|th)?(?:\s+of)?[\s-]+$MONTH\.?,?(?:[\s-]+\d{4})?\b""", RegexOption.IGNORE_CASE),
        Regex("""\b$MONTH\.?\s+\d{1,2}(?:st|nd|rd|th)?(?:,?\s+\d{4})?\b""", RegexOption.IGNORE_CASE),
        Regex("""\b\d{4}-\d{2}-\d{2}\b"""),
        Regex("""\b\d{1,2}[/.]\d{1,2}[/.]\d{2,4}\b"""),
        Regex("""\b(?:mon|tues|wednes|thurs|fri|satur|sun)day\b""", RegexOption.IGNORE_CASE),
    )
    private val time = Regex("""\b\d{1,2}(?:[:.]\d{2})?\s?(?:am|pm|a\.m\.|p\.m\.)|\b(?:[01]?\d|2[0-3]):[0-5]\d\b""", RegexOption.IGNORE_CASE)
    // A currency word must start a word: "1 Hrs 457.00" in an invoice's labour column is not "Rs 457.00".
    private val amount = Regex(
        """(?:₹|(?<![a-z])(?:rs\.?|inr|usd|us\$|eur|gbp)|\$|€|£)\s?\d[\d,]*(?:\.\d+)?(?:\s?(?:lakhs?|crores?|k|million|m)\b)?|\b\d[\d,]*(?:\.\d+)?\s?(?:lakhs?|crores?|rupees|inr|usd|dollars|eur|euros|gbp|pounds|/-)""",
        RegexOption.IGNORE_CASE,
    )
    /** "Total 4,825.09", "Grand total: ₹ 4825", "Total amount due Rs. 38,300": the figure a total labels. */
    private val subtotalLabel = Regex("""\bsub[\s-]*total\b""", RegexOption.IGNORE_CASE)
    private val totalLabel = Regex("""\btotal\b""", RegexOption.IGNORE_CASE)
    private val totalFigure = Regex(
        """\b(?:grand |net |sub[\s-]*)?total\b(?:\s+(?:amount|due|payable|price|cost|value|incl\.?|including|tax|gst|is|was|of))*\s*[:=\-]?\s*((?:₹|(?<![a-z])(?:rs\.?|inr|usd)|\$|€|£)?\s?\d[\d,]*(?:\.\d+)?)""",
        RegexOption.IGNORE_CASE,
    )
    private val email = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+""")
    private val phone = Regex("""(?<![\w/])\+?\d[\d\s-]{8,15}\d(?![\w/])""")

    private val stop = setOf(
        "the", "and", "for", "are", "was", "were", "what", "which", "who", "whom", "when", "where", "why", "how",
        "does", "did", "this", "that", "these", "those", "there", "with", "from", "about", "into", "say", "says",
        "said", "tell", "show", "find", "give", "please", "file", "document", "doc", "pdf", "page", "pages", "text",
        "can", "you", "your", "mine", "any", "all", "much", "many", "have", "has", "had", "its", "they", "them",
        "summarize", "summarise", "summary", "read", "explain", "mention", "fily", "hey", "okay", "time", "date",
        "is", "it", "my", "me", "of", "to", "in", "on", "at", "be", "do", "an", "a", "will", "would", "should",
        "key", "points", "main", "overview", "gist", "cost", "price", "amount", "total", "email", "phone", "number",
        "contact", "mobile", "deadline", "due",
    )
    private val sentenceBreak = Regex("""(?<=[.!?])\s+|\n+""")
    private val wordPattern = Regex("""[\p{L}\p{N}]+""")

    fun kind(question: String): AnswerKind {
        val text = question.lowercase().trim()
        return when {
            summary.containsMatchIn(text) -> AnswerKind.Summary
            contactAsked.containsMatchIn(text) -> AnswerKind.Contact
            whenAsked.containsMatchIn(text) -> AnswerKind.When
            howMuch.containsMatchIn(text) -> AnswerKind.HowMuch
            else -> AnswerKind.Other
        }
    }

    /** The question's own content words ("budget", "flight"), stemmed; empty for "summarise this". */
    fun terms(question: String): Set<String> =
        words(question).filter { it.length >= 3 && it !in stop }.map(::stem).toSet()

    /** The question's content words as typed, longest first, for the library's full-text search. */
    fun searchWords(question: String): List<String> =
        words(question).filter { it.length >= 3 && it !in stop }.distinct().sortedByDescending(String::length)

    /**
     * The value a [kind] question asks for, from the best-matching sentence that holds one. Null when no
     * sentence that shares the question's words (or, for a question with none, any sentence) has a value.
     */
    fun fact(kind: AnswerKind, question: String, passages: List<FilyPassage>, fileName: String = ""): FilyFact? {
        if (kind !in setOf(AnswerKind.When, AnswerKind.HowMuch, AnswerKind.Contact)) return null
        // Words that only name the file ("Falcon" in "Falcon notes") find the file, not the sentence.
        val wanted = terms(question) - terms(fileName.substringBeforeLast('.'))
        val wantsTotal = kind == AnswerKind.HowMuch && totalLabel.containsMatchIn(question) &&
            !subtotalLabel.containsMatchIn(question)
        val wantsEmail = emailAsked.containsMatchIn(question.lowercase())
        val candidates = sentences(passages).asSequence().mapNotNull { (sentence, page) ->
            // The last total that is not a subtotal: "Subtotal 900 Tax 162 Total 1062" totals 1062.
            val labelled = if (wantsTotal) {
                totalFigure.findAll(sentence).lastOrNull { !it.value.trimStart().startsWith("sub", ignoreCase = true) }
                    ?.groupValues?.get(1)?.trim()?.trimEnd(',')
            } else {
                null
            }
            // A currency-prefixed subtotal must not re-enter through generic amount extraction.
            if (wantsTotal && labelled == null && subtotalLabel.containsMatchIn(sentence)) return@mapNotNull null
            val value = labelled ?: valueIn(kind, sentence, wantsEmail) ?: return@mapNotNull null
            val stems = words(sentence).map(::stem).toSet()
            val overlap = wanted.count { it in stems }
            if (wanted.isNotEmpty() && overlap == 0) return@mapNotNull null
            var score = overlap.toDouble()
            if (wantsTotal && totalLabel.containsMatchIn(sentence)) score += 1.5
            FilyFact(value, sentence.trim(), page) to score
        }
        return candidates.maxByOrNull { it.second }?.first
    }

    private fun valueIn(kind: AnswerKind, sentence: String, wantsEmail: Boolean): String? = when (kind) {
        AnswerKind.When -> dates.firstNotNullOfOrNull { it.find(sentence)?.value?.trim()?.trimEnd(',') }?.let { date ->
            val clock = time.find(sentence)?.value?.trim()
            if (clock != null && clock !in date) "$date at $clock" else date
        } ?: time.find(sentence)?.value?.trim()
        AnswerKind.HowMuch -> amount.find(sentence)?.value?.trim()?.trimEnd(',')
        AnswerKind.Contact -> if (wantsEmail) email.find(sentence)?.value
        else phone.find(sentence)?.value?.trim()?.takeIf { digits -> digits.count(Char::isDigit) in 10..13 } ?: email.find(sentence)?.value
        else -> null
    }

    /**
     * Up to [count] key sentences in document order: each sentence is scored by how much it shares with
     * the rest (TextRank's similarity, one pass), with a lift for the opening and, when the question names
     * a topic, for sentences about it; near-duplicates are skipped.
     */
    fun keyPoints(passages: List<FilyPassage>, question: String, count: Int = 3): List<KeyPoint> {
        val all = sentences(passages)
            .map { (text, page) -> text.trim() to page }
            .filter { (text, _) -> text.length in 40..320 && text.count(Char::isLetter) > text.length / 2 }
            .take(MAX_SENTENCES)
        if (all.isEmpty()) return emptyList()
        val bags = all.map { (text, _) -> words(text).filter { it.length >= 3 && it !in stop }.map(::stem).toSet() }
        val topic = terms(question)
        val scores = all.indices.map { i ->
            var centrality = 0.0
            for (j in all.indices) {
                if (i == j || bags[i].isEmpty() || bags[j].isEmpty()) continue
                val shared = bags[i].count { it in bags[j] }
                if (shared > 0) centrality += shared / (ln(bags[i].size + 1.0) + ln(bags[j].size + 1.0))
            }
            val opening = if (i < 3) 1.25 else 1.0
            val onTopic = 1.0 + topic.count { it in bags[i] }
            centrality * opening * onTopic
        }
        val chosen = ArrayList<Int>()
        for (i in all.indices.sortedByDescending { scores[it] }) {
            if (chosen.size == count) break
            if (chosen.any { jaccard(bags[it], bags[i]) > 0.5 }) continue
            chosen += i
        }
        return chosen.sorted().map { KeyPoint(all[it].first, all[it].second) }
    }

    /** The passage that shares most of the question's words, for "here is what the file says". */
    fun bestPassage(question: String, passages: List<FilyPassage>): FilyPassage? {
        val wanted = terms(question)
        if (passages.isEmpty()) return null
        if (wanted.isEmpty()) return passages.first()
        return passages.maxByOrNull { passage ->
            val stems = words(passage.text).map(::stem).toSet()
            wanted.count { it in stems }
        }?.takeIf { passage -> words(passage.text).map(::stem).any { it in wanted } }
    }

    /** A sentence trimmed for speech: at most [max] characters, cut between words. */
    fun quote(text: String, max: Int = 180): String {
        val clean = text.replace(Regex("""\s+"""), " ").trim()
        if (clean.length <= max) return clean
        return clean.take(max).substringBeforeLast(' ').trimEnd(',', ';', ':') + "…"
    }

    private fun sentences(passages: List<FilyPassage>): List<Pair<String, Int?>> =
        passages.flatMap { passage -> passage.text.split(sentenceBreak).filter(String::isNotBlank).map { it to passage.page } }

    private fun jaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val shared = a.count { it in b }
        return shared.toDouble() / (a.size + b.size - shared)
    }

    private fun words(text: String): List<String> = wordPattern.findAll(text.lowercase()).map { it.value }.toList()

    private fun stem(word: String): String = when {
        word.length > 5 && word.endsWith("ing") -> word.dropLast(3)
        word.length > 4 && word.endsWith("ies") -> word.dropLast(3) + "y"
        word.length > 4 && word.endsWith("es") -> word.dropLast(2)
        word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> word.dropLast(1)
        word.length > 4 && word.endsWith("ed") -> word.dropLast(2)
        else -> word
    }

    private const val MAX_SENTENCES = 400
}
