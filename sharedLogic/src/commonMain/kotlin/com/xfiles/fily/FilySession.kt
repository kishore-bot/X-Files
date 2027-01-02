package com.xfiles.fily

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A file listed on screen: its assistant ID and the name shown. */
data class ListedFile(val documentId: String, val name: String)

data class FilyAppState(
    val route: String,
    val openDocumentId: String? = null,
    val selectedFileIds: List<String> = emptyList(),
    val pdfSaveStatus: PdfSaveStatus? = null,
    /** The open file's name as the user sees it ("invoice_march.pdf"). */
    val openFileName: String? = null,
    /** The library filter shown ("slides", "all"); null outside the library. */
    val section: String? = null,
)

/**
 * One spoken conversation with Fily: the model decides, [ToolExecutor] acts, and the tool's JSON
 * goes back to the model for a grounded reply. Exact screen commands skip the model. Not
 * thread-safe; callers ask one question at a time.
 */
class FilySession(
    /** Continues a rendered prompt, constrained by a GBNF grammar; [ModelManager.complete] in the app. */
    private val complete: suspend (prompt: String, grammar: String) -> String,
    private val tools: ToolExecutor,
    private val access: AssistantAccess,
    private val today: () -> String,
    private val reader: ReaderControl = ReaderControl(),
    /** Names of the library's files; only used, on the device, to help speech recognition. */
    private val fileNames: () -> List<String> = { emptyList() },
    /** Debug trace of tool results and built-in commands; a no-op in release builds. */
    private val log: (String) -> Unit = {},
    /** What Fily is doing now ("Reading Falcon meeting notes…"), shown while the model works. */
    private val progress: (String) -> Unit = {},
    /** The user's reminders and notes; null where they aren't offered. */
    private val personal: FilyPersonal? = null,
    /**
     * Like [complete], with room for a thought before the answer; null while the model can't think or the user
     * switched it off. Returns null when the prompt leaves no room, so the direct answer is used instead.
     */
    private val think: () -> (suspend (prompt: String, grammar: String) -> String?)? = { null },
) {
    /** Completed exchanges, oldest first; each starts with the user's turn. */
    private val history = ArrayList<List<FilyTurn>>()

    /** The assistant ID of the document on screen, set by the UI; null in the library. */
    var openDocumentId: String? = null

    /** Reads current UI state on every model step, including after tool handoffs. */
    var appState: (() -> FilyAppState)? = null
    private var lastAction: FilyActionReceipt? = null

    /**
     * The files listed on the library screen, top first, set by the UI: for "open the second file". It is
     * still the library's list while a file is open from it, for "open the next file".
     */
    var listedFiles: () -> List<ListedFile> = { emptyList() }

    /** Leaves the open file as the back button does (unsaved-changes prompt included); set by the UI. */
    var closeDocument: (() -> Boolean)? = null

    /** Shows a library section ("slides", "recent"), leaving any open file first; set by the UI. */
    var showSection: ((String) -> Unit)? = null

    /** What is on screen, reported to the model as APP_STATE. */
    val screen: FilyScreen
        get() {
            val app = appState?.invoke()
            val document = (if (app != null) app.openDocumentId else openDocumentId)?.let(tools::alias)
            val position = if (document != null) reader.target.value?.position else null
            return FilyScreen(
                selectedDocumentId = document,
                pageCount = position?.pageCount,
                readerCapabilities = if (document != null) reader.operations else emptyList(),
                route = app?.route,
                page = position?.page,
                sheet = position?.sheet?.take(100),
                cell = position?.cell,
                selectedFileIds = app?.selectedFileIds.orEmpty().take(20).map(tools::alias),
                lastAction = lastAction,
                pdfSaveStatus = app?.pdfSaveStatus,
                openFileName = if (document != null) app?.openFileName?.take(MAX_NAME_CHARS) else null,
                section = if (document == null) app?.section else null,
                // The top of the list on screen, so "the second one" or "this text file" can be resolved.
                listed = if (document == null) {
                    listedFiles().take(MAX_LISTED).map { ListedFile(tools.alias(it.documentId), it.name.take(MAX_NAME_CHARS)) }
                } else {
                    emptyList()
                },
            )
        }

    /**
     * The part of the next question's prompt that is known before it is asked: the rules, the tools a question
     * about the open file gets, and what is on screen. Null with no file open or without content access.
     */
    fun promptHead(): String? {
        val screen = screen
        if (screen.selectedDocumentId == null || !access.enabled.value || !access.contentAccess.value) return null
        val system = FilyPrompt.system(ToolSelector.select(TYPICAL_QUESTION, screen, tools.supported))
        val state = FilyPrompt.appState(enabled = true, contentAllowed = true, today = today(), screen = screen)
        return FilyPrompt.head(system, FilyTurn(FilyRole.User, state))
    }

    /** Returns the text to show and speak. */
    suspend fun ask(request: String): String {
        // The settings switch is the last word: off means Fily does nothing at all.
        if (!access.enabled.value) return OFF_REPLY
        val screen = screen
        if (pdfSaveQuestion.matches(request.trim())) {
            return screen.pdfSaveStatus?.reply ?: "I don't have a confirmed PDF save for the current screen."
        }
        personalReply(request)?.let { return it }
        QuickCommands.parse(request, screen.readerCapabilities, screen.pageCount)?.let { return quick(request, it) }
        val show = showSection
        QuickCommands.librarySection(request)?.takeIf { show != null }?.let { section ->
            log("Built-in: section $section")
            if (screen.selectedDocumentId != null && closeDocument?.invoke() != true) return "Finish or discard your changes first."
            show!!(section)
            val reply = if (section == "all") "Showing all your files." else "Showing ${section.replaceFirstChar(Char::uppercase)}."
            remember(listOf(
                FilyTurn(FilyRole.User, request),
                FilyTurn(FilyRole.Assistant, buildJsonObject { put("kind", "reply"); put("text", reply); put("citations", buildJsonArray { }) }.toString()),
            ))
            return reply
        }
        val close = closeDocument
        if (close != null && QuickCommands.isClose(request)) {
            if (screen.selectedDocumentId == null) return "No file is open."
            log("Built-in: close")
            val closed = close()
            lastAction = FilyActionReceipt("closeDocument", if (closed) "done" else "blocked")
            return finish(
                mutableListOf(FilyTurn(FilyRole.User, request)),
                AfterTool.Say(if (closed) "Closed." else "Finish or discard your changes first."),
            )
        }
        val justOffered = offered
        offered = emptyList()
        if (justOffered.isNotEmpty()) {
            (QuickCommands.listPosition(request) ?: QuickCommands.choicePosition(request))?.let { return openListed(request, justOffered, it) }
        }
        // "open the next file" in the reader: the neighbor in the library list the file was opened from.
        val current = screen.selectedDocumentId
        if (current != null) QuickCommands.neighborFile(request)?.let { step ->
            val listed = listedFiles()
            val here = listed.indexOfFirst { tools.alias(it.documentId) == current }
            if (here == -1) return "I can't tell which list this file came from. Go back and pick the next one."
            val target = here + step
            if (target !in listed.indices) return if (step > 0) "This is the last file in the list." else "This is the first file in the list."
            log("Built-in: neighbor $step")
            return openListed(request, listed, target)
        }
        if (screen.selectedDocumentId == null) QuickCommands.listPosition(request)?.let { position ->
            val listed = listedFiles()
            if (listed.isNotEmpty()) return openListed(request, listed, position)
        }
        // "describe the first slide" in the Slides list: the key points of that listed file, by name.
        if (screen.selectedDocumentId == null && access.contentAccess.value) QuickCommands.listQuestion(request)?.let { position ->
            val listed = listedFiles()
            val file = (if (position == -1) listed.lastOrNull() else listed.getOrNull(position))
                ?: return if (listed.isEmpty()) "No files are listed here." else "There ${if (listed.size == 1) "is only 1 file" else "are only ${listed.size} files"} on screen."
            val alias = tools.alias(file.documentId)
            tools.question = SUMMARY_REQUEST
            answerFromOpenFile(SUMMARY_REQUEST, alias, AnswerKind.Summary)?.let { return "${FilyReplies.spoken(file.name)}. $it" }
        }
        val toolNames = ToolSelector.select(request, screen, tools.supported)
        val system = FilyPrompt.system(toolNames)
        val grammar = FilyGrammar.forTools(toolNames)
        tools.question = request
        val exchange = mutableListOf(FilyTurn(FilyRole.User, request))
        val evidence = mutableListOf<DocumentEvidence>()
        var requestedEvidence = false
        val open = screen.selectedDocumentId
        // Fixed recipes first: the app finds dates, amounts, contacts and key points itself, which a
        // small model does unreliably, and answers at once. Anything else goes to the model below.
        // They find one value, so "how much more is X than Y" goes to the model when it can think it through.
        val thinks = open != null && FilyThinking.suits(request) && ToolSelector.readsOpenFile(request, screen) && think() != null
        val kind = if (thinks) AnswerKind.Other else FilyAnswers.kind(request)
        if (access.contentAccess.value) {
            if (open != null && ToolSelector.readsOpenFile(request, screen)) {
                answerFromOpenFile(request, open, kind)?.let { return it }
            } else if (open == null && kind in LIBRARY_FACTS && !fileDetails.containsMatchIn(request.lowercase()) && FilyAnswers.searchWords(request).isNotEmpty()) {
                answerFromLibrary(request, kind)?.let { return it }
            }
        }
        if (open != null && "getDocumentExcerpt" in toolNames && ToolSelector.readsOpenFile(request, screen)) {
            // The app takes the model's first, trained step itself: read the open file. A small
            // model sometimes skips it and answers without the text; it now only writes the answer.
            val args = buildJsonObject { put("documentId", open); put("maxChars", EXCERPT_CHARS) }
            exchange += FilyTurn(FilyRole.Assistant, buildJsonObject {
                put("kind", "tool"); put("name", "getDocumentExcerpt"); put("arguments", args)
            }.toString())
            progress(working("getDocumentExcerpt", args))
            val stepEvidence = mutableListOf<DocumentEvidence>()
            val result = tools.execute("getDocumentExcerpt", args) { stepEvidence.addAll(it) }
            log("Built-in: read open file -> ${result.take(300)}")
            exchange += FilyTurn(FilyRole.Tool, result)
            requestedEvidence = true
            val parsed = recordResult("getDocumentExcerpt", result)
            if (parsed != null && parsed["status"] != JsonPrimitive("failed")) evidence.addAll(stepEvidence)
            // A refusal (content switch off, file gone) gets its fixed sentence without the model.
            (parsed?.let { FilyReplies.afterTool("getDocumentExcerpt", args, it, request, tools::nameOf) } as? AfterTool.Say)
                ?.let { return finish(exchange, it) }
        }
        repeat(MAX_TOOL_STEPS + 1) { step ->
            val current = this.screen
            val state = FilyTurn(FilyRole.User, FilyPrompt.appState(access.enabled.value, access.contentAccess.value, today(), current))
            val earlier = history.takeLast(MAX_HISTORY_EXCHANGES).flatten()
            val prompt = FilyPrompt.render(system, listOf(state) + earlier + exchange)
            val thought = if (thinks && step == 0 && evidence.isNotEmpty()) {
                progress("Thinking it through…")
                think()?.invoke(prompt + FilyThinking.OPENING, FilyGrammar.thinking)?.let(FilyThinking::split)
            } else {
                null
            }
            if (thought == null) progress(if (exchange.any { it.role == FilyRole.Tool }) "Writing the answer…" else "Thinking…")
            val raw = thought?.answer ?: complete(prompt, grammar).trim()
            val response = parseModelResponse(raw)
            exchange += FilyTurn(FilyRole.Assistant, raw)
            val toolName = response.toolName
            if (response.kind != "tool" || toolName == null || step == MAX_TOOL_STEPS) {
                val spoken = spokenTextFor(response)
                if (response.kind == "reply" && (requestedEvidence || Grounding.hasPageCitation(spoken))) {
                    exchange.removeAt(exchange.lastIndex)
                    val checked = Grounding.check(spoken, evidence, thought?.thought.orEmpty(), request)
                    // An answer the file doesn't support is replaced by what the file does say, when part of it matches.
                    val said = if (checked == Grounding.NOT_FOUND) fileSays(request, evidence) ?: checked else checked
                    return finish(exchange, AfterTool.Say(said))
                }
                remember(exchange)
                if (response.kind == "tool") return "I couldn't finish that. Try asking another way."
                return spoken
            }
            if (toolName in Grounding.CONTENT_TOOLS) requestedEvidence = true
            val stepEvidence = mutableListOf<DocumentEvidence>()
            val result = if (toolName in toolNames) {
                progress(working(toolName, response.toolArgs))
                tools.execute(toolName, withOpenFile(response.toolArgs, this.screen)) { stepEvidence.addAll(it) }
            } else UNOFFERED_TOOL
            log("Tool $toolName -> ${result.take(300)}")
            exchange += FilyTurn(FilyRole.Tool, result)
            // Action results get a fixed, accurate sentence; only content answers go back to the model.
            val parsed = recordResult(toolName, result)
            if (parsed != null && parsed["status"] != JsonPrimitive("failed")) evidence.addAll(stepEvidence)
            when (val next = parsed?.let { FilyReplies.afterTool(toolName, response.toolArgs, it, request, tools::nameOf) }) {
                is AfterTool.Say -> return finish(exchange, next)
                is AfterTool.Open -> {
                    val args = buildJsonObject { put("documentId", next.documentId) }
                    exchange += FilyTurn(FilyRole.Assistant, buildJsonObject {
                        put("kind", "tool"); put("name", "openDocument"); put("arguments", args)
                    }.toString())
                    val opened = tools.execute("openDocument", args)
                    log("Built-in: open result ${next.documentId} -> $opened")
                    exchange += FilyTurn(FilyRole.Tool, opened)
                    val say = recordResult("openDocument", opened)
                        ?.let { FilyReplies.afterTool("openDocument", args, it, request, tools::nameOf) } as? AfterTool.Say
                    return finish(exchange, say ?: AfterTool.Say("I couldn't open it."))
                }
                null -> {}
            }
        }
        error("unreachable")
    }

    /** Reminders and notes, answered without the model. */
    private suspend fun personalReply(request: String): String? {
        val personal = personal ?: return null
        val day = ExpiryDates.epochDay(today()) ?: return null
        val app = appState?.invoke()
        val documentId = if (app != null) app.openDocumentId else openDocumentId
        val open = documentId?.let { OpenFile(it, tools.nameOf(tools.alias(it)) ?: app?.openFileName ?: "this file") }
        val reply = personal.answer(request, open, day, access.contentAccess.value, tools, progress) ?: return null
        offered = emptyList()
        log("Built-in: reminders and notes")
        // Not kept in the model's history: the notes and dates are the user's own, and it wasn't trained on these turns.
        return reply
    }

    /**
     * The open-file recipes: a date, amount or contact pulled from the best-matching sentence, or the key
     * points of the file (or of the part the question names). Null hands the question to the model.
     */
    private suspend fun answerFromOpenFile(request: String, open: String, kind: AnswerKind): String? {
        if (kind == AnswerKind.Other) return null
        val name = tools.nameOf(open)?.let(FilyReplies::spoken)
        progress(if (name != null) "Reading $name…" else "Reading the file…")
        val text = if (kind == AnswerKind.Summary) {
            val topical = FilyAnswers.terms(request).isNotEmpty()
            val passages = (if (topical) tools.answerPassages(open, request, TOPIC_CHARS) else tools.wholeDocument(open)) ?: return null
            val points = FilyAnswers.keyPoints(passages, request)
            if (points.isEmpty()) return null
            val heading = if (topical) "Here's what it says about that:" else "Here are the key points:"
            heading + points.mapIndexed { index, point -> "\n${index + 1}. ${FilyAnswers.quote(point.text, 220)}${pageNote(point.page)}" }.joinToString("")
        } else {
            val passages = tools.answerPassages(open, request, FACT_CHARS) ?: return null
            val fact = FilyAnswers.fact(kind, request, passages, tools.nameOf(open).orEmpty()) ?: return null
            "${fact.value.replaceFirstChar(Char::uppercase)}. The file says: “${FilyAnswers.quote(fact.sentence)}”${pageNote(fact.page)}"
        }
        log("Answer engine ($kind) -> ${text.take(200)}")
        return finish(mutableListOf(FilyTurn(FilyRole.User, request)), AfterTool.Say(text, citations = listOf(open)))
    }

    /**
     * "When is my flight?" with no file open: the library's full-text search finds the files that mention
     * it, and the first one holding the asked value answers, naming the file. Null hands it to the model.
     */
    private suspend fun answerFromLibrary(request: String, kind: AnswerKind): String? {
        progress("Searching your files…")
        val words = FilyAnswers.searchWords(request)
        val matches = tools.contentMatches(words.joinToString(" "), LIBRARY_FILES)
            .ifEmpty { tools.contentMatches(words.first(), LIBRARY_FILES) }
        for (file in matches) {
            val alias = tools.alias(file.documentId)
            val name = FilyReplies.spoken(file.name)
            progress("Reading $name…")
            val passages = tools.answerPassages(alias, request, FACT_CHARS) ?: continue
            val fact = FilyAnswers.fact(kind, request, passages, file.name) ?: continue
            val text = "${fact.value.replaceFirstChar(Char::uppercase)}, from $name: “${FilyAnswers.quote(fact.sentence)}”${pageNote(fact.page)}"
            log("Answer engine library ($kind) -> ${text.take(200)}")
            return finish(mutableListOf(FilyTurn(FilyRole.User, request)), AfterTool.Say(text, citations = listOf(alias), offered = listOf(file)))
        }
        return null
    }

    /** The honest fallback: the passage that best matches the question, quoted, instead of "not found". */
    private fun fileSays(request: String, evidence: List<DocumentEvidence>): String? {
        if (FilyAnswers.terms(request).isEmpty()) return null
        val best = FilyAnswers.bestPassage(request, evidence.map { FilyPassage(it.text, it.page) }) ?: return null
        return "I'm not sure of the exact answer. Here's what the file says: “${FilyAnswers.quote(best.text, 240)}”${pageNote(best.page)}"
    }

    private fun pageNote(page: Int?): String = if (page != null) " (page $page)." else "."

    /** A short line for the step about to run; file names come from the app, never from the model. */
    private fun working(tool: String, args: JsonObject?): String {
        val id = (args?.get("documentId") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: screen.selectedDocumentId
        val name = id?.let(tools::nameOf)?.let(FilyReplies::spoken)
        return when (tool) {
            "getDocumentExcerpt" -> if (name != null) "Reading $name…" else "Reading the file…"
            "findTextInDocument" -> if (name != null) "Searching $name…" else "Searching the file…"
            "getDocumentInfo" -> "Checking the file…"
            "searchLibrary", "searchDocuments" -> "Searching your files…"
            "listRecentDocuments" -> "Checking recent files…"
            "openDocument" -> "Opening the file…"
            else -> "Working on it…"
        }
    }

    /** A blank document ID ("what does page 2 say" with a PDF open) means the open file. */
    private fun withOpenFile(args: JsonObject?, screen: FilyScreen): JsonObject? {
        val open = screen.selectedDocumentId ?: return args
        val id = (args?.get("documentId") as? JsonPrimitive)?.contentOrNull
        if (args == null || !args.containsKey("documentId") || !id.isNullOrBlank()) return args
        return JsonObject(args + ("documentId" to JsonPrimitive(open)))
    }

    private fun finish(exchange: MutableList<FilyTurn>, say: AfterTool.Say): String {
        exchange += FilyTurn(FilyRole.Assistant, buildJsonObject {
            put("kind", "reply"); put("text", say.text)
            put("citations", buildJsonArray { say.citations.forEach { add(JsonPrimitive(it)) } })
        }.toString())
        remember(exchange)
        say.offered?.let { offered = it }
        return say.text
    }

    /** The files Fily just listed ("I found 3 files…"): "the second one" picks from these next. */
    private var offered: List<ListedFile> = emptyList()

    fun clear() {
        history.clear()
        offered = emptyList()
        lastAction = null
        personal?.clear()
    }

    private fun recordResult(tool: String, result: String): JsonObject? {
        val json = runCatching { Json.parseToJsonElement(result).jsonObject }.getOrNull()
        val status = (json?.get("status") as? JsonPrimitive)?.contentOrNull
        if (status != null) lastAction = FilyActionReceipt(tool.take(48), status)
        return json
    }

    /** About files themselves (opened, size, added), which the library tools answer, not their text. */
    private val fileDetails = Regex("""\b(open(ed)?|recent(ly)?|modified|created|added|saved|download(ed)?|size|big|space|storage)\b""")

    private val pdfSaveQuestion = Regex(
        """(?i)^(?:hey fily[, ]+)?(?:did (?:I|you) save (?:the |that |this |my )?pdf|did (?:the |that |this |my )?pdf save|(?:was|is) (?:the |that |this |my )?pdf saved)[?.!]*$""",
    )

    /**
     * Words the recognizer should expect: Fily's commands, and the words in file names when the
     * user has let the assistant see the library.
     */
    fun speechHints(): List<String> {
        val words = if (access.enabled.value) fileWords() else emptyList()
        return (COMMAND_HINTS + words).distinct()
    }

    /**
     * Of the recognizer's guesses, the one that is a command for this screen, else the one that
     * names the most file-name words, else its own first choice.
     */
    fun bestTranscript(heard: List<String>): String {
        // "so", "an", "um": the recognizer caught a stray word, not a request. Blank means keep listening.
        val alternatives = heard.filterNot(QuickCommands::isNoise)
        val first = alternatives.firstOrNull().orEmpty()
        val screen = screen
        alternatives.firstOrNull { QuickCommands.parse(it, screen.readerCapabilities, screen.pageCount) != null }?.let { return it }
        if (screen.selectedDocumentId == null) alternatives.firstOrNull { QuickCommands.listPosition(it) != null }?.let { return it }
        if (screen.selectedDocumentId != null) alternatives.firstOrNull(QuickCommands::isClose)?.let { return it }
        alternatives.firstOrNull { QuickCommands.librarySection(it) != null }?.let { return it }
        val known = if (access.enabled.value) fileWords().map(String::lowercase).toSet() else return first
        val scored = alternatives.map { text -> text to text.lowercase().split(Regex("[^a-z0-9]+")).count { it in known } }
        val best = scored.maxByOrNull { it.second } ?: return first
        return if (best.second > (scored.firstOrNull()?.second ?: 0)) best.first else first
    }

    private fun fileWords(): List<String> = fileNames().asSequence()
        .flatMap { it.substringBeforeLast('.').split(Regex("[^A-Za-z0-9]+")).asSequence() }
        // Two letters keep abbreviations such as "CV".
        .filter { it.length >= 2 && !it.all(Char::isDigit) }
        .distinctBy(String::lowercase)
        .take(MAX_FILE_HINTS)
        .toList()

    /** Runs a recognised screen command directly, recorded as the model would have done it. */
    private suspend fun quick(request: String, command: QuickCommand): String {
        val result = reader.run(command.operation, command.value)
        log("Built-in: ${command.operation} ${command.value.orEmpty()} -> ${result.failure ?: "done"}")
        val position = result.position
        val reply = QuickCommands.reply(command, position.page, position.pageCount, position.sheet, position.cell, result.failure)
        val call = buildJsonObject {
            put("kind", "tool")
            put("name", "controlReader")
            put("arguments", buildJsonObject {
                put("operation", command.operation)
                command.value?.let { put("value", it) }
            })
        }
        val outcome = if (result.failure != null) {
            buildJsonObject { put("status", "failed"); put("reason", result.failure) }
        } else {
            buildJsonObject { put("status", "done"); position.page?.let { put("page", it) }; position.pageCount?.let { put("pageCount", it) } }
        }
        lastAction = FilyActionReceipt(command.operation, if (result.failure == null) "done" else "failed")
        val answer = buildJsonObject {
            put("kind", "reply")
            put("text", reply)
            put("citations", buildJsonArray { })
        }
        remember(listOf(
            FilyTurn(FilyRole.User, request),
            FilyTurn(FilyRole.Assistant, call.toString()),
            FilyTurn(FilyRole.Tool, outcome.toString()),
            FilyTurn(FilyRole.Assistant, answer.toString()),
        ))
        return reply
    }

    /** "open the second file": opens it directly, recorded as the model would have done it. */
    private suspend fun openListed(request: String, listed: List<ListedFile>, position: Int): String {
        val file = (if (position == -1) listed.lastOrNull() else listed.getOrNull(position))
            ?: return "There ${if (listed.size == 1) "is only 1 file" else "are only ${listed.size} files"} on screen."
        val args = buildJsonObject { put("documentId", file.documentId) }
        val result = tools.execute("openDocument", args)
        log("Built-in: open listed #$position -> $result")
        val opened = "\"opened\"" in result
        val reply = if (opened) "Opening ${FilyReplies.spoken(file.name)}." else "I couldn't open ${FilyReplies.spoken(file.name)}."
        val alias = tools.alias(file.documentId)
        remember(listOf(
            FilyTurn(FilyRole.User, request),
            FilyTurn(FilyRole.Assistant, buildJsonObject {
                put("kind", "tool"); put("name", "openDocument"); put("arguments", buildJsonObject { put("documentId", alias) })
            }.toString()),
            FilyTurn(FilyRole.Tool, result),
            FilyTurn(FilyRole.Assistant, buildJsonObject {
                put("kind", "reply"); put("text", reply); put("citations", buildJsonArray { if (opened) add(kotlinx.serialization.json.JsonPrimitive(alias)) })
            }.toString()),
        ))
        return reply
    }

    private fun remember(exchange: List<FilyTurn>) {
        history += exchange.map(::compact)
        while (history.size > MAX_HISTORY_EXCHANGES) history.removeAt(0)
    }

    /**
     * Earlier passages stay in history only as a short head: the answer that used them is already
     * there, and two full excerpts would overflow the model's context ("what does page 2 say" after
     * two questions) and slow every later request.
     */
    private fun compact(turn: FilyTurn): FilyTurn {
        if (turn.role != FilyRole.Tool || turn.content.length <= MAX_HISTORY_TOOL_CHARS) return turn
        val json = runCatching { Json.parseToJsonElement(turn.content).jsonObject }.getOrNull() ?: return turn
        val text = (json["text"] as? JsonPrimitive)?.contentOrNull ?: return turn
        if (text.length <= MAX_HISTORY_TEXT_CHARS) return turn
        val shorter = JsonObject(json + ("text" to JsonPrimitive(text.take(MAX_HISTORY_TEXT_CHARS).trimEnd() + "…")) + ("truncated" to JsonPrimitive(true)))
        return FilyTurn(turn.role, shorter.toString())
    }

    private companion object {
        const val MAX_HISTORY_TOOL_CHARS = 400
        const val MAX_HISTORY_TEXT_CHARS = 200
        const val MAX_TOOL_STEPS = 3
        /** What training asked for; the executor caps it to what fits the context. */
        const val EXCERPT_CHARS = 1500
        const val MAX_HISTORY_EXCHANGES = 2
        /** Retrieval budgets for the answer engine: a fact needs a few passages, a topic a few more. */
        const val FACT_CHARS = 3000
        const val TOPIC_CHARS = 4000
        const val LIBRARY_FILES = 3
        val LIBRARY_FACTS = setOf(AnswerKind.When, AnswerKind.HowMuch, AnswerKind.Contact)
        const val UNOFFERED_TOOL = """{"status":"failed","reason":"unsupported_tool"}"""
        const val MAX_FILE_HINTS = 80
        /** Listed files told to the model: enough for "the third one", few enough to keep the prompt short. */
        const val MAX_LISTED = 5
        const val SUMMARY_REQUEST = "summarise this"
        const val TYPICAL_QUESTION = "what does it say"
        const val MAX_NAME_CHARS = 60
        const val OFF_REPLY = "Fily is turned off. Switch on \"Fily and assistants\" in About Xfiles to use me."
        val COMMAND_HINTS = listOf(
            "Fily", "next page", "previous page", "go to page", "zoom in", "zoom out", "scroll down", "scroll up",
            "select cell", "next sheet", "next photo", "rotate", "play", "pause", "open", "find", "resume", "CV",
            "PDF", "invoice", "receipt", "bookmark", "share", "print", "scan", "merge",
            "slides section", "PDF section", "docs section", "sheets section", "images section", "recent files", "close", "go back",
        )
    }
}
