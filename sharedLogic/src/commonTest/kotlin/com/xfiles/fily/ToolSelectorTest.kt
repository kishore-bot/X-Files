package com.xfiles.fily

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ToolSelectorTest {
    private val all = FilyPrompt.toolNames
    private val library = FilyScreen()
    private val pdf = FilyScreen(
        selectedDocumentId = "doc_1",
        readerCapabilities = listOf("next_page", "previous_page", "go_to_page", "scroll_down", "scroll_up", "scroll_top", "scroll_bottom"),
    )

    private fun tools(request: String, screen: FilyScreen) = ToolSelector.select(request, screen, all)

    @Test
    fun aNamedFileCanBeSearchedWhileAnotherIsOpen() {
        // "resume" is also a playback word; the search must survive the four-tool cut.
        val offered = tools("open my resume", pdf)
        assertTrue("searchLibrary" in offered, offered.toString())
        assertTrue(offered.size <= 4)
    }

    @Test
    fun questionsAboutTheOpenFileDoNotSearchTheLibrary() {
        assertFalse("searchLibrary" in tools("what is the total", pdf))
    }

    @Test
    fun naturalPhrasingsOfferTheMatchingTool() {
        assertTrue("controlReader" in tools("keep scrolling", pdf))
        assertTrue("openTextEditor" in tools("open the text editor", library))
        assertTrue("openImagesToPdf" in tools("make a pdf from my photos", library))
    }

    @Test
    fun neverMoreThanFourTools() {
        for (request in listOf("make a pdf from my photos", "bookmark the next page and share it", "open my resume", "clean up duplicate files")) {
            assertTrue(tools(request, pdf).size <= 4, request)
            assertTrue(tools(request, library).size <= 4, request)
        }
    }
}
