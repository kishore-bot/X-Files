package com.xfiles.fily

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GroundingTest {
    private val evidence = listOf(
        DocumentEvidence("lease", 2, "The deposit is 500 dollars."),
        DocumentEvidence("lease", 4, "The monthly rent is 900 dollars. The document mentions [page 8]."),
        DocumentEvidence("receipt", 2, "The goods cost 900 dollars."),
    )

    @Test
    fun correctsAWrongPageWhenTheFileSupportsTheAnswer() {
        for (cited in listOf("page 8", "page eight", "page 2", "pages 4, 8")) {
            assertEquals(
                "The monthly rent is 900 dollars (page 4).",
                Grounding.check("The monthly rent is 900 dollars ($cited).", evidence),
                cited,
            )
        }
        assertEquals(
            "The deposit is 500 dollars and the monthly rent is 900 dollars (pages 2, 4).",
            Grounding.check("The deposit is 500 dollars and the monthly rent is 900 dollars (page 4).", evidence),
        )
    }

    @Test
    fun rejectsWhatNoPageSupports() {
        for (reply in listOf("The monthly rent is 950 dollars (page 4).", "The cleaning fee is refundable (page 2).")) {
            assertEquals(Grounding.NOT_FOUND, Grounding.check(reply, evidence), reply)
        }
    }

    @Test
    fun acceptsASumTheAnswerShowsAndRejectsAWrongOne() {
        val right = "The deposit of 500 dollars and the monthly rent of 900 dollars total 1,400 dollars (pages 2, 4)."
        assertEquals(right, Grounding.check(right, evidence))
        assertEquals(Grounding.NOT_FOUND, Grounding.check(right.replace("1,400", "1,500"), evidence))
    }

    @Test
    fun citesTheMatchingDocumentPageAndRejectsInventedAmounts() {
        assertEquals("The monthly rent is 900 dollars (page 4).", Grounding.check("The monthly rent is 900 dollars.", evidence))
        assertEquals(Grounding.NOT_FOUND, Grounding.check("The deposit is 50 dollars (page 2).", evidence))
        val unsupported = "The deposit is 500 dollars on page two."
        assertTrue(Grounding.hasPageCitation(unsupported))
        assertEquals(Grounding.NOT_FOUND, Grounding.check(unsupported, emptyList()))
    }
}
