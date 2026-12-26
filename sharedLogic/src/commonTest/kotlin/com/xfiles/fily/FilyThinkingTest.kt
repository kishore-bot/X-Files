package com.xfiles.fily

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class FilyThinkingTest {
    private val bill = listOf(
        DocumentEvidence("doc_1", 1, "Item 1 rate INR 1,850.00 per unit. Item 3 rate INR 3,200.00 per unit."),
        DocumentEvidence("doc_1", 2, "Car service estimate Rs 8,500."),
        DocumentEvidence("doc_1", 3, "Laptop repair estimate Rs 6,800. Credits 1,82,500.00 and debits 1,12,340.25."),
    )

    @Test
    fun thinksAboutComparisonsAndReasonsButNotSimpleFacts() {
        for (question in listOf(
            "how much more is the room than the extra bed?",
            "what is the total of the valuation fee and legal fee?",
            "why was the claim rejected?",
            "how do I cancel this?",
            "who approves it and who signs it?",
            "what is the security deposit for 3 nights?",
        )) assertTrue(FilyThinking.suits(question), question)
        for (question in listOf("what is the total amount due?", "when is my flight?", "how much is the rent?", "who is the sender?")) {
            assertFalse(FilyThinking.suits(question), question)
        }
    }

    @Test
    fun splitsTheThoughtFromTheAnswer() {
        val answer = """{"kind":"reply","text":"Yes.","citations":[]}"""
        assertEquals(FilyThinking.Thought("2 + 2 = 4.", answer), FilyThinking.split("2 + 2 = 4.\n</think>\n\n$answer"))
        assertNull(FilyThinking.split("still going"))
        assertNull(FilyThinking.split("ok\n</think>\n\n{\"kind\":\"reply\",\"te"))
        assertNull(FilyThinking.split(answer))
    }

    @Test
    fun acceptsASumOfTheFilesFiguresAndCorrectsAWrongOne() {
        val right = "The total estimated cost is Rs 15,300, with the car service and the laptop repair. (pages 2, 3)"
        assertEquals(right, Grounding.check(right, bill, "8,500 + 6,800 = 15,300."))
        assertEquals(Grounding.NOT_FOUND, Grounding.check(right, bill))
        assertEquals(
            "Item 3 costs 1,350 rupees more per unit than Item 1. (page 1)",
            Grounding.check("Item 3 costs 450 rupees more per unit than Item 1. (page 1)", bill, "3,200 - 1,850 = 450."),
        )
    }

    @Test
    fun rejectsASumOfFiguresTheFileDoesNotHave() {
        assertEquals(
            Grounding.NOT_FOUND,
            Grounding.check("The car service and tax cost Rs 9,000. (page 2)", bill, "8,500 + 500 = 9,000."),
        )
    }

    @Test
    fun workedOutFiguresKeepTheFilesGroupingAndDecimals() {
        val known = setOf("182500", "112340.25", "8.5", "4.5")
        assertEquals("70,159.75", ThoughtSums.find("1,82,500 - 1,12,340.25 = 70,000", known).single().correct)
        assertEquals("2,94,840.25", ThoughtSums.find("1,82,500 + 1,12,340.25 = 2", known).single().correct)
        assertEquals("4.0", ThoughtSums.find("8.5 - 4.5 = 4.0 kg.", known).single().correct)
        assertTrue(ThoughtSums.find("24 - 10 = 14", known).isEmpty())
    }

    @Test
    fun multipliesDividesAndTakesAPercentage() {
        val known = setOf("200", "3", "960", "6", "100", "5000", "18", "9800", "2.5")
        fun correct(thought: String) = ThoughtSums.find(thought, known).single().correct
        assertEquals("600", correct("200 × 3 = 500."))
        assertEquals("600", correct("SGD 200 x 3 nights = SGD 600"))
        assertEquals("160", correct("960 hours / 6 months = 150 hours"))
        assertEquals("900", correct("5,000 * 18% = 90"))
        assertEquals("24,500", correct("2.5 × 9,800 = 24,000"))
        assertEquals("33.33", correct("100 ÷ 3 = 33.33"))
        assertEquals("33", correct("100 ÷ 3 = 33"))
        assertEquals("33.33", correct("100 ÷ 3 = 35"))
        assertEquals("5,600", correct("5,000 + 200 × 3 = 5,000"))
        assertTrue(ThoughtSums.find("200 / 0 = 0", known + "0").isEmpty())
    }

    @Test
    fun goesOnWithAnEarlierResult() {
        val known = setOf("3450", "450", "2850")
        assertEquals(
            listOf("3,900", "1,050"),
            ThoughtSums.find("3,450 + 450 = 3,800. 3,800 - 2,850 = 950.", known).map { it.correct },
        )
    }

    @Test
    fun readsUnitsButNeverMixesThem() {
        val known = setOf("5.8", "4.2", "2", "30", "10")
        assertEquals("1.6", ThoughtSums.find("5.8 GW - 4.2 GW = 1.4 GW", known).single().correct)
        assertTrue(ThoughtSums.find("2 hours - 30 minutes = 28", known).isEmpty())
        assertTrue(ThoughtSums.find("10 am - 2 pm = 4 hours", known).isEmpty())
    }

    @Test
    fun aCountMayComeFromTheQuestionButOnlyInASum() {
        val hotel = listOf(DocumentEvidence("doc_1", 1, "A refundable security deposit of SGD 200 per night is collected."))
        val answer = "The security deposit for 3 nights is SGD 600. (page 1)"
        val question = "what is the security deposit for 3 nights?"
        assertEquals(answer, Grounding.check(answer, hotel, "200 × 3 = 600.", question))
        assertEquals(answer, Grounding.check("The security deposit for 3 nights is SGD 500. (page 1)", hotel, "200 × 3 = 500.", question))
        assertEquals(Grounding.NOT_FOUND, Grounding.check(answer, hotel, "200 × 3 = 600."))
        assertEquals(Grounding.NOT_FOUND, Grounding.check("The security deposit for 3 nights is SGD 200. (page 1)", hotel, "", question))
        assertTrue(ThoughtSums.find("3 × 4 = 12", setOf("200"), setOf("3", "4")).isEmpty())
    }

    @Test
    fun theThoughtIsNeverSaidOrRemembered() = runTest {
        val prompts = mutableListOf<String>()
        val session = session(
            think = { prompt, _ ->
                prompts += prompt
                "secret 900 - 500 = 400.\n</think>\n\n{\"kind\":\"reply\",\"text\":\"The rent is 400 dollars more than the deposit. (page 1)\",\"citations\":[\"doc_1\"]}"
            },
        )
        repeat(2) {
            assertEquals("The rent is 400 dollars more than the deposit. (page 1)", session.ask("how much more is the rent than the deposit?"))
        }
        assertFalse("secret" in prompts.last())
        assertTrue(prompts.last().startsWith(assertNotNull(session.promptHead())))
    }

    @Test
    fun anUnfinishedThoughtFallsBackToADirectAnswer() = runTest {
        val direct = """{"kind":"reply","text":"The rent is 900 dollars. (page 1)","citations":["doc_1"]}"""
        for (unfinished in listOf("still going", null)) {
            assertEquals("The rent is 900 dollars. (page 1)", session(think = { _, _ -> unfinished }, direct).ask("why is the rent high?"))
        }
    }

    private fun session(think: suspend (String, String) -> String?, direct: String? = null): FilySession {
        val store = HashMap<String, String>()
        val access = AssistantAccess(object : FilyPreferences {
            override fun get(key: String) = store[key]
            override fun put(key: String, value: String) { store[key] = value }
        }).apply { setEnabled(true) }
        val file = FilyDocument("u1", "Lease.pdf", 10, modifiedAt = 1_000)
        val documents = object : FilyDocuments {
            override fun all() = listOf(file)
            override fun recent() = listOf(file)
            override fun resolve(id: String) = file.takeIf { it.id == id }
            override suspend fun text(id: String, limit: Int) =
                FilyExcerpt("The rent is 900 dollars. The deposit is 500 dollars.", truncated = false, pageStarts = listOf(0))
        }
        return FilySession(
            complete = { _, _ -> direct ?: error("The thought should answer") },
            tools = ToolExecutor(access, documents, ReaderControl(), { FilyHandoff.Accepted }),
            access = access,
            today = { "2026-12-24" },
            think = { think },
        ).apply { openDocumentId = "u1" }
    }
}
