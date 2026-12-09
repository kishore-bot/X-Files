package com.xfiles.fily

/**
 * Picks the few tools a request plausibly needs. The model was trained with 2-5 tools in its
 * prompt, never the whole catalog, and a short list also keeps the prompt fast to read.
 */
internal object ToolSelector {
    // Each schema costs 45-180 prompt tokens; training used 2-5.
    private const val MAX_TOOLS = 4

    private val rules: List<Pair<Regex, List<String>>> = listOf(
        """\b(scan|scanner|camera)\b""" to listOf("openScanner"),
        """\b(text from|ocr|read (the )?text (in|from)) .*(image|photo|picture)|\bimage to text\b""" to listOf("openImageToText"),
        """\b(share|send)\b""" to listOf("prepareShareDocument", "prepareShareDocuments"),
        """\bprint\b""" to listOf("preparePrintDocument"),
        """\bbookmark""" to listOf("listBookmarks", "openBookmark", "addBookmark"),
        """\b(merge|combine|join)\b""" to listOf("mergePdfDocuments"),
        """\b(extract|split|pull out)\b.*\bpages?\b""" to listOf("extractPdfPages"),
        """\b(organi[sz]e|reorder|rearrange)\b.*\bpages?\b""" to listOf("prepareOrganizePdf"),
        """\bresize\b|\bpage size\b""" to listOf("prepareResizePdf"),
        """\b(pdf|pages?) (to|into|as) (images?|pictures?|photos?|jpe?g|png)\b""" to listOf("preparePdfToImages"),
        """\b(pdf|it) (to|into|as) (text|txt)\b""" to listOf("preparePdfToText"),
        """\bzip\b""" to listOf("preparePdfToZip"),
        """\bpassword\b""" to listOf("openPasswordTool"),
        """\bpdf tools?\b""" to listOf("openPdfTools"),
        """\b(images?|photos?|pictures?) (to|into) (a )?pdf\b|\bpdf (from|of|with|out of) (my |these |the |some |all )?(images?|photos?|pictures?)\b""" to listOf("openImagesToPdf", "createPdfFromImages"),
        """\btext (to|into) (a )?pdf\b|\b(make|create|write) (a )?pdf\b""" to listOf("openTextToPdf", "createPdfFromText"),
        """\b(note|text file|text editor|draft|write down|jot)\b""" to listOf("openTextEditor", "createTextDocument"),
        """\b(tidy|clean ?up|duplicates?|copies|declutter)\b""" to listOf("openTidyUp", "startTidyScan", "getTidyReport"),
        """\b(similar|look-?alikes?)\b""" to listOf("openSimilarDocuments"),
        """\b(page|zoom|scroll|scrolling|play|pause|resume|seek|subtitles?|audio track|rotate|next|previous|back|contents|source|preview|cell|sheet)\b""" to listOf("controlReader"),
        """\b(open|show me|launch|view)\b""" to listOf("openDocument"),
        """\b(recent|recently|last opened|opened)\b""" to listOf("listRecentDocuments"),
        """\b(find|search|where|look for|latest|newest|oldest|biggest|largest|which|any)\b""" to listOf("searchLibrary"),
        """\b(word|phrase|mention|mentions|occurrences?|appear)\b""" to listOf("findTextInDocument"),
        """\b(say|says|said|about|summar\w*|describe|explain|amount|total|due|deadline|date|who|what|how much|read)\b""" to listOf("getDocumentExcerpt"),
        """\b(how big|size|when (was|did)|modified|details|info)\b""" to listOf("getDocumentInfo"),
    ).map { (pattern, tools) -> Regex(pattern) to tools }

    /** With a file open, only these words send a question to the library instead of to that file. */
    private val elsewhere = Regex("""\b(find|search|look for|another|other|open|latest|newest|oldest|recent|recently|library|files)\b""")
    private val libraryTools = setOf("searchLibrary", "openDocument", "listRecentDocuments")

    private val question = Regex("""\?\s*$|^(who|what|when|where|why|how|which|whose|is|are|was|were|does|do|did|can|could|will|should|tell me|explain|give me)\b""")

    /**
     * True when the request is a question about the open file that only needs its text, such as
     * "who is sending the budget" or "summarise this". The app reads the file itself first, which
     * is the model's trained first step, so the small model only has to write the answer.
     */
    fun readsOpenFile(request: String, screen: FilyScreen): Boolean {
        if (screen.selectedDocumentId == null) return false
        val text = request.lowercase().trim()
        if (elsewhere.containsMatchIn(text)) return false
        // As in select: with a file open and no word pointing elsewhere, "which city" or "where is the
        // signature" is about that file, so the search words "which" and "where" do not count.
        val matched = rules.filter { (regex, _) -> regex.containsMatchIn(text) }.flatMap { it.second }.toSet() - libraryTools
        return if (matched.isEmpty()) question.containsMatchIn(text) else matched == setOf("getDocumentExcerpt")
    }

    fun select(request: String, screen: FilyScreen, available: Set<String>): List<String> {
        val text = request.lowercase()
        // "Which is my current company?" with the CV open is about the CV, not a library search.
        val aboutOpenFile = screen.selectedDocumentId != null && !elsewhere.containsMatchIn(text)
        val matched = rules.filter { (regex, _) -> regex.containsMatchIn(text) }.flatMap { it.second }
            .filter { !aboutOpenFile || it !in libraryTools }
        val base = if (screen.selectedDocumentId != null) {
            listOf("getDocumentExcerpt", "findTextInDocument") + if (aboutOpenFile) emptyList() else listOf("searchLibrary")
        } else {
            listOf("searchLibrary", "openDocument", "listRecentDocuments")
        }
        val readerOnly = setOf("controlReader")
        val picked = (matched + base)
            .filter { it in available }
            .filter { it !in readerOnly || screen.readerCapabilities.isNotEmpty() }
            .distinct()
        val offered = picked.take(MAX_TOOLS)
        // A named file is found by searching first. "Open my resume" with a PDF open also matches the
        // reader's "resume", and the cut must not drop the search the request needs.
        return if ("searchLibrary" in picked && "searchLibrary" !in offered) offered.dropLast(1) + "searchLibrary" else offered
    }
}
