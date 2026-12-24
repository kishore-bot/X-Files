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
        )) assertTrue(FilyThinking.suits(question), question)
        for (question in listOf("what is the total amount due?", "when is my flight?", "how much is the rent?", "who is the sender?")) {
            assertFalse(FilyThinking.suits(question), question)
        }
    }

    @Test
    fun splitsTheThoughtFromTheAnswer() {
        val answer = """{"kind":"reply","text":"Yes.","citations":[]}"""
        assertEquals(FilyThinking.Thought("2 + 2 = 4.", answer), FilyThinking.split("<think>\n2 + 2 = 4.\n</think>\n\n$answer"))
        assertNull(FilyThinking.split("<think>\nstill going"))
        assertNull(FilyThinking.split("<think>\nok\n</think>\n\n{\"kind\":\"reply\",\"te"))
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
    fun theThoughtIsNeverSaidOrRemembered() = runTest {
        val prompts = mutableListOf<String>()
        val session = session(
            think = { prompt, _ ->
                prompts += prompt
                "<think>\nsecret 900 - 500 = 400.\n</think>\n\n{\"kind\":\"reply\",\"text\":\"The rent is 400 dollars more than the deposit. (page 1)\",\"citations\":[\"doc_1\"]}"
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
        for (unfinished in listOf("<think>\nstill going", null)) {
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
