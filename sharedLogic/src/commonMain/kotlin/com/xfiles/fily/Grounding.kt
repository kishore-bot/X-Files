package com.xfiles.fily

/** Trusted passage metadata is supplied by the document source, independently of the file's text. */
internal data class DocumentEvidence(val documentId: String, val page: Int?, val text: String)

internal object Grounding {
    val CONTENT_TOOLS = setOf("getDocumentExcerpt", "findTextInDocument")
    const val NOT_FOUND = "I couldn't find that in the file."

    private const val MIN_SUPPORT = 0.5
    private const val MIN_WORDS_TO_JUDGE = 2
    private val NUMBER = Regex("""\d+(?:[.,:/-]\d+)*""")
    private val WORD = Regex("""[\p{L}\p{N}]+""")
    private const val PAGE_NUMBER = """(?:\d+|zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty)"""
    private val PAGE_MENTION = Regex(
        """\b(?:pages?|pp?\.)\s*($PAGE_NUMBER(?:\s*(?:[,–-]|\band\b|\bto\b|\bor\b)\s*$PAGE_NUMBER)*)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val PAGE_RANGE = Regex("""($PAGE_NUMBER)\s*(?:[–-]|\bto\b)\s*($PAGE_NUMBER)""", RegexOption.IGNORE_CASE)
    private val PAGE_TOKEN = Regex("""\b$PAGE_NUMBER\b""", RegexOption.IGNORE_CASE)

    fun hasPageCitation(reply: String): Boolean = PAGE_MENTION.containsMatchIn(reply)

    /** Checks lexical support, with exact page metadata for citations. */
    fun check(reply: String, evidence: List<DocumentEvidence>): String = check(reply, evidence, thought = "")

    /**
     * As above, for an answer that came with a [thought]. A figure that isn't in the file is accepted when the
     * thought works it out from figures that are, and a sum the model got wrong is corrected in the answer.
     * The [question] may give a figure too, such as the 3 in "for 3 nights", but only as part of such a sum.
     * A wrong page is corrected too, when the file supports the answer on another one.
     */
    fun check(reply: String, evidence: List<DocumentEvidence>, thought: String, question: String = ""): String {
        val excerpts = evidence.filter { it.text.isNotBlank() }
        if (excerpts.isEmpty()) return NOT_FOUND
        if (reply == NOT_FOUND) return reply
        val text = excerpts.joinToString("\n") { it.text }
        val known = numbers(text)
        val sums = ThoughtSums.find(thought, known, ThoughtSums.counts(question, text))
        // A wrong result that is also a figure in the file is left alone: it may be there as itself.
        val corrected = sums.filter { it.stated != it.correct && ThoughtSums.canonical(it.stated) !in known }.fold(reply, ::correct)
        val results = sums.map { ThoughtSums.canonical(it.correct) }.toSet()
        val asked = if (numbers(PAGE_MENTION.replace(corrected, "")).any { it in results }) sums.flatMap { it.asked } else emptyList()
        return supported(corrected, excerpts, results + asked)
    }

    /** Puts the right result in place of the wrong one, but never touches a page number. */
    private fun correct(reply: String, sum: CheckedSum): String {
        val pages = PAGE_MENTION.findAll(reply).map { it.range }.toList()
        val wrong = ThoughtSums.canonical(sum.stated)
        return NUMBER.replace(reply) { found ->
            if (ThoughtSums.canonical(found.value) == wrong && pages.none { found.range.first in it }) sum.correct else found.value
        }
    }

    private fun supported(reply: String, excerpts: List<DocumentEvidence>, workedOut: Set<String>): String {
        val mentions = PAGE_MENTION.findAll(reply).toList()
        val content = PAGE_MENTION.replace(reply, "")
        val stated = numbers(content)
        val sums = if (SAYS_SUM.containsMatchIn(content)) {
            workedOut + ThoughtSums.among(stated, numbers(excerpts.joinToString("\n") { it.text }))
        } else {
            workedOut
        }
        // "Minus", "difference" and the like describe the sum; the file has no reason to say them.
        val words = if (stated.any { it in sums }) keyWords(content) - ARITHMETIC else keyWords(content)
        val numbers = stated - sums
        val documents = excerpts.groupBy { it.documentId }
        val supportedDocuments = documents.values.filter { supports(it, words, numbers) }
        if (supportedDocuments.isEmpty()) return NOT_FOUND

        val pages = mentions.flatMap { mentionedPages(it.groupValues[1]) ?: return NOT_FOUND }.toSet()
        if (pages.isNotEmpty()) {
            val matchingDocuments = supportedDocuments.filter { supportsOn(it, pages, words, numbers) }
            if (matchingDocuments.size == 1) return reply
            val document = supportedDocuments.singleOrNull() ?: return NOT_FOUND
            val mention = mentions.singleOrNull() ?: return NOT_FOUND
            val right = supportingPages(document, pages, words, numbers) ?: return NOT_FOUND
            return reply.replaceRange(mention.range, if (right.size == 1) "page ${right[0]}" else "pages ${right.joinToString()}")
        }
        val document = supportedDocuments.singleOrNull() ?: return reply
        val supportingPages = document.filter { it.page != null }.groupBy { it.page }
            .filterValues { supports(it, words, numbers) }
        val page = supportingPages.keys.singleOrNull() ?: return reply
        return reply.trimEnd().trimEnd('.') + " (page $page)."
    }

    private fun supportsOn(document: List<DocumentEvidence>, pages: Set<Int>, words: List<String>, numbers: Set<String>): Boolean =
        if (pages.size == 1) supports(document.filter { it.page in pages }, words, numbers)
        else supportsTogether(document, pages, words, numbers)

    /**
     * The page that supports an answer, or else the two that do together: those [cited] first, then those that
     * share the most words with it.
     */
    private fun supportingPages(document: List<DocumentEvidence>, cited: Set<Int>, words: List<String>, numbers: Set<String>): List<Int>? {
        val known = document.filter { it.page != null }.groupBy { it.page!! }
            .mapValues { (_, passages) -> keyWords(passages.joinToString("\n") { it.text }).toHashSet() }
        val pages = known.keys.sorted()
        val pairs = pages.flatMapIndexed { index, first -> pages.drop(index + 1).map { listOf(first, it) } }
        return sequenceOf(pages.map(::listOf), pairs).firstNotNullOfOrNull { choices ->
            choices.filter { supportsOn(document, it.toSet(), words, numbers) }.maxWithOrNull(
                compareBy<List<Int>>({ choice -> choice.count { it in cited } }, { choice -> words.count { word -> choice.any { word in known.getValue(it) } } }),
            )
        }
    }

    /** "(pages 1, 2)": the cited pages hold the whole answer between them, and each one holds some of it. */
    private fun supportsTogether(document: List<DocumentEvidence>, pages: Set<Int>, words: List<String>, numbers: Set<String>): Boolean =
        supports(document.filter { it.page in pages }, words, numbers) && pages.all { page ->
            val text = document.filter { it.page == page }.joinToString("\n") { it.text }
            val known = keyWords(text).toHashSet()
            words.any { it in known } || numbers(text).any { it in numbers }
        }

    private fun mentionedPages(text: String): List<Int>? {
        val pages = mutableListOf<Int>()
        for (range in PAGE_RANGE.findAll(text)) {
            val first = spokenNumber(range.groupValues[1]) ?: return null
            val last = spokenNumber(range.groupValues[2]) ?: return null
            if (first < 1 || last < first || last - first > 20) return null
            pages += first..last
        }
        for (token in PAGE_TOKEN.findAll(PAGE_RANGE.replace(text, ""))) {
            val page = spokenNumber(token.value)?.takeIf { it > 0 } ?: return null
            pages.add(page)
        }
        return pages.takeIf { it.isNotEmpty() }
    }

    private fun supports(excerpts: List<DocumentEvidence>, words: List<String>, requiredNumbers: Set<String>): Boolean {
        if (excerpts.isEmpty()) return false
        val text = excerpts.joinToString("\n") { it.text }
        if (!numbers(text).containsAll(requiredNumbers)) return false
        if (words.size < MIN_WORDS_TO_JUDGE) return true
        val known = keyWords(text).toHashSet()
        return words.count { it in known }.toDouble() / words.size >= MIN_SUPPORT
    }

    private fun numbers(text: String): Set<String> =
        NUMBER.findAll(text).map { ThoughtSums.canonical(it.value) }.toSet()

    private fun keyWords(text: String): List<String> = WORD.findAll(text.lowercase())
        .map { it.value }
        .filter { it.length >= 4 && it !in STOP && !it.all(Char::isDigit) }
        .map { it.take(6) }
        .distinct()
        .toList()

    /** An answer that says it is a sum may state one that only its own figures show. */
    private val SAYS_SUM = Regex(
        """\b(total|combin\w*|differen\w*|more|less|higher|lower|remain\w*|sum|together|altogether|add\w*|increas\w*|decreas\w*|longer|shorter|extra|left)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Six-letter heads, as [keyWords] cuts them. */
    private val ARITHMETIC = setOf(
        "rupees", "dollar", "euros", "pounds", "minus", "plus", "leaves", "leavin", "differ", "combin", "total", "calcul",
        "both", "increa", "decrea", "higher", "lower", "overal", "extra", "come", "comes", "gives", "giving", "adding", "added",
        "subtra", "less", "expens", "cheape", "making", "altoge", "togeth", "remain",
    )

    private val STOP = setOf(
        "this", "that", "with", "from", "have", "your", "file", "document", "there", "their", "which",
        "what", "when", "about", "says", "said", "they", "will", "would", "should", "could", "been",
        "were", "into", "also", "only", "just", "some", "more", "than", "then", "here", "page", "pages",
    )
}
