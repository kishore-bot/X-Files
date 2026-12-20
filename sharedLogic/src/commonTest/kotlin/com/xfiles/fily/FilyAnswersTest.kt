package com.xfiles.fily

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class FilyAnswersTest {
    private val notes = listOf(
        FilyPassage("Project Falcon kickoff. The budget review meeting is on 12 March 2026 at 3 pm in room 4.", 1),
        FilyPassage("Lena will send the budget. The total cost is ₹45,000 including tax. Advance paid: ₹5,000.", 2),
        FilyPassage("Questions go to lena.k@example.com or +91 98765 43210.", 3),
    )

    @Test
    fun classifiesWhatAQuestionWants() {
        assertEquals(AnswerKind.When, FilyAnswers.kind("When is the meeting?"))
        assertEquals(AnswerKind.When, FilyAnswers.kind("what is the deadline"))
        assertEquals(AnswerKind.HowMuch, FilyAnswers.kind("how much is the total"))
        assertEquals(AnswerKind.Contact, FilyAnswers.kind("what's Lena's email"))
        assertEquals(AnswerKind.Summary, FilyAnswers.kind("Summarise this"))
        assertEquals(AnswerKind.Summary, FilyAnswers.kind("explain the refund policy"))
        assertEquals(AnswerKind.Summary, FilyAnswers.kind("what is this about"))
        // "this file" once slipped past to the model, which can invent the figures it summarises.
        assertEquals(AnswerKind.Summary, FilyAnswers.kind("Right, what is this file about"))
        assertEquals(AnswerKind.Summary, FilyAnswers.kind("what does this document say"))
        assertEquals(AnswerKind.Summary, FilyAnswers.kind("what's that pdf about"))
        assertEquals(AnswerKind.Other, FilyAnswers.kind("who is sending the budget"))
    }

    @Test
    fun findsTheDateTheQuestionIsAbout() {
        val fact = assertNotNull(FilyAnswers.fact(AnswerKind.When, "When is the budget meeting?", notes))
        assertEquals("12 March 2026 at 3 pm", fact.value)
        assertEquals(1, fact.page)
    }

    @Test
    fun prefersTheTotalAmount() {
        val fact = assertNotNull(FilyAnswers.fact(AnswerKind.HowMuch, "how much is the total cost", notes))
        assertEquals("₹45,000", fact.value)
        assertEquals(2, fact.page)
    }

    @Test
    fun readsTheLabelledTotalNotAnHoursColumn() {
        // A service invoice as the phone read it: "1 Hrs 457.00" is a labour line, not "Rs 457.00".
        val invoice = listOf(FilyPassage("998729 0 Paid 457.00 1 Hrs 457.00 100.00 457.00 0.00 Total 4825.09 Remarks for Sublet Job", 2))
        assertEquals("4825.09", FilyAnswers.fact(AnswerKind.HowMuch, "okay the total amount in this PDF", invoice)?.value)
        val bill = listOf(FilyPassage("Subtotal 900 Tax 162 Total 1062", 1))
        assertEquals("1062", FilyAnswers.fact(AnswerKind.HowMuch, "what is the total", bill)?.value)
        val due = listOf(FilyPassage("The total due is INR 38,300, by 10 September 2026.", 1))
        assertEquals("INR 38,300", FilyAnswers.fact(AnswerKind.HowMuch, "what is the total", due)?.value)
    }

    @Test
    fun skipsCurrencySubtotalsWhenLookingForFinalTotal() {
        for (label in listOf("Subtotal", "Sub-total", "Sub total")) {
            val question = "What is the total?"
            val invoice = listOf(FilyPassage("$label ₹900\nTax ₹162\nTotal ₹1062", 1))
            assertEquals("₹1062", FilyAnswers.fact(AnswerKind.HowMuch, question, invoice)?.value)
            val partial = listOf(FilyPassage("$label ₹900", 1))
            assertNull(FilyAnswers.fact(AnswerKind.HowMuch, question, partial))
        }
    }

    @Test
    fun findsEmailOrPhone() {
        assertEquals("lena.k@example.com", FilyAnswers.fact(AnswerKind.Contact, "what is Lena's email", notes)?.value)
        assertEquals("+91 98765 43210", FilyAnswers.fact(AnswerKind.Contact, "Lena's phone number", notes)?.value)
    }

    @Test
    fun noFactWhenNoSentenceIsAboutTheQuestion() {
        assertNull(FilyAnswers.fact(AnswerKind.When, "when is the flight", notes))
        assertNull(FilyAnswers.fact(AnswerKind.Other, "who is sending the budget", notes))
    }

    @Test
    fun keyPointsAreCentralDistinctAndInOrder() {
        val text = listOf(
            FilyPassage(
                "Cloud models change the security model of an application. " +
                    "The backend must own identity, permissions and data access for every model call. " +
                    "Tokens are counted per user so quotas and cost limits can be enforced. " +
                    "The backend must own identity and permissions for every model call made. " +
                    "Lunch was served at noon in the main hall for all of the visitors.",
                1,
            ),
        )
        val points = FilyAnswers.keyPoints(text, "summarise this", count = 3)
        assertEquals(3, points.size)
        assertTrue(points.none { "Lunch" in it.text })
        assertEquals(1, points.count { "identity" in it.text })
    }

    @Test
    fun bestPassageNeedsAMatchingWord() {
        assertEquals(2, FilyAnswers.bestPassage("who sends the budget total", notes)?.page)
        assertNull(FilyAnswers.bestPassage("weather tomorrow", notes))
    }

    @Test
    fun openFileFactsAndSummariesSkipTheModel() = runTest {
        val session = session(openId = "u1")
        val date = session.ask("When is the budget meeting?")
        assertTrue(date.startsWith("12 March 2026 at 3 pm."), date)
        assertTrue("(page 1)" in date, date)
        val summary = session.ask("summarise this")
        assertTrue(summary.startsWith("Here are the key points:"), summary)
    }

    @Test
    fun libraryFactsNameTheFile() = runTest {
        val reply = session(openId = null).ask("how much is the Falcon total")
        assertTrue(reply.startsWith("₹45,000, from Falcon notes"), reply)
    }

    private fun session(openId: String?): FilySession {
        val store = HashMap<String, String>()
        val access = AssistantAccess(object : FilyPreferences {
            override fun get(key: String) = store[key]
            override fun put(key: String, value: String) { store[key] = value }
        }).apply { setEnabled(true) }
        val file = FilyDocument("u1", "Falcon notes.pdf", 10, modifiedAt = 1_000)
        val text = notes.joinToString("\n") { it.text }
        val starts = notes.runningFold(0) { at, passage -> at + passage.text.length + 1 }.dropLast(1)
        val documents = object : FilyDocuments {
            override fun all() = listOf(file)
            override fun recent() = listOf(file)
            override fun resolve(id: String) = file.takeIf { it.id == id }
            override suspend fun text(id: String, limit: Int) = FilyExcerpt(text, truncated = false, pageStarts = starts)
            override suspend fun searchContent(query: String, limit: Int) = listOf(file)
        }
        val tools = ToolExecutor(access, documents, ReaderControl(), { FilyHandoff.Accepted })
        return FilySession(
            complete = { _, _ -> error("The answer engine should answer without the model") },
            tools = tools,
            access = access,
            today = { "2026-12-07" },
        ).apply { openDocumentId = openId }
    }
}
