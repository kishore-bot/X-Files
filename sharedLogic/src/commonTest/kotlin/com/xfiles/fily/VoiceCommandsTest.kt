package com.xfiles.fily

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the phone's recognizer actually heard in testing, and what each should do. */
class VoiceCommandsTest {
    @Test
    fun strayWordsAreNotRequests() {
        assertTrue(QuickCommands.isNoise("so"))
        assertTrue(QuickCommands.isNoise("an"))
        assertTrue(QuickCommands.isNoise("um, okay"))
        assertTrue(QuickCommands.isNoise(""))
        assertFalse(QuickCommands.isNoise("no"))
        assertFalse(QuickCommands.isNoise("sheets"))
        assertFalse(QuickCommands.isNoise("so what is the total"))
    }

    @Test
    fun fileHeardAsFiveStillOpensTheListedFile() {
        assertEquals(0, QuickCommands.listPosition("open the first five"))
        assertEquals(1, QuickCommands.listPosition("open the second fine"))
        assertEquals(0, QuickCommands.listPosition("open the first file"))
    }

    @Test
    fun sectionsNamedOnTheirOwn() {
        assertEquals("slides", QuickCommands.librarySection("go to sliders"))
        assertEquals("slides", QuickCommands.librarySection("and next slide section"))
        assertEquals("slides", QuickCommands.librarySection("go to slides"))
        assertEquals("sheets", QuickCommands.librarySection("sheets"))
        assertEquals("sheets", QuickCommands.librarySection("go to sheet section"))
        assertEquals("pdf", QuickCommands.librarySection("the pdf tab"))
        // A reader command and a file name are not sections.
        assertNull(QuickCommands.librarySection("next slide"))
        assertNull(QuickCommands.librarySection("notes"))
        assertNull(QuickCommands.librarySection("open my notes"))
    }

    @Test
    fun questionsAboutAListedFile() {
        assertEquals(0, QuickCommands.listQuestion("describe first slide"))
        assertEquals(1, QuickCommands.listQuestion("what's in the second file"))
        assertEquals(-1, QuickCommands.listQuestion("summarise the last one"))
        assertEquals(2, QuickCommands.listQuestion("tell me about the third presentation"))
        assertNull(QuickCommands.listQuestion("what is the total"))
        assertNull(QuickCommands.listQuestion("open the first file"))
    }

    @Test
    fun fileAliasesAreNotSpoken() {
        assertEquals(
            "It's a pH calculator with a color-coded pH scale.",
            withoutAliases("It's a pH calculator with a color-coded pH scale. (doc_1)"),
        )
        assertEquals("I opened this file.", withoutAliases("I opened doc_3."))
    }

    @Test
    fun nextAndPreviousFile() {
        assertEquals(1, QuickCommands.neighborFile("open next file"))
        assertEquals(1, QuickCommands.neighborFile("Open the next one, please"))
        assertEquals(1, QuickCommands.neighborFile("open next 5")) // heard on the phone for "open next file"
        assertEquals(-1, QuickCommands.neighborFile("go to the previous document"))
        assertEquals(-1, QuickCommands.neighborFile("previous file"))
        assertNull(QuickCommands.neighborFile("next page"))
        assertNull(QuickCommands.neighborFile("open the last file"))
        assertNull(QuickCommands.neighborFile("open the next invoice from Priya"))
        // Not a scroll in the reader, so it reaches neighborFile.
        val scrolling = listOf("scroll_down", "scroll_up", "scroll_top", "scroll_bottom")
        assertNull(QuickCommands.parse("go to the next file", scrolling))
        assertNull(QuickCommands.parse("take me to the previous document", scrolling))
        assertEquals(1, QuickCommands.neighborFile("go to the next file"))
    }
}
