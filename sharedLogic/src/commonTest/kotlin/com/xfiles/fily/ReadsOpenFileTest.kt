package com.xfiles.fily

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReadsOpenFileTest {
    private val open = FilyScreen(selectedDocumentId = "doc_1")

    @Test
    fun questionsAboutTheOpenFileReadItFirst() {
        assertTrue(ToolSelector.readsOpenFile("who is sending the budget", open))
        assertTrue(ToolSelector.readsOpenFile("Summarise this", open))
        assertTrue(ToolSelector.readsOpenFile("When is the meeting?", open))
        assertTrue(ToolSelector.readsOpenFile("is Lena coming", open))
        // "which" and "where" are search words, but not with a file open and nothing pointing elsewhere.
        assertTrue(ToolSelector.readsOpenFile("which city", open))
        assertTrue(ToolSelector.readsOpenFile("where is the signature", open))
    }

    @Test
    fun actionsAndLibraryRequestsStayWithTheModel() {
        assertFalse(ToolSelector.readsOpenFile("share this", open))
        assertFalse(ToolSelector.readsOpenFile("what does page 2 say", open))
        assertFalse(ToolSelector.readsOpenFile("does it mention Marco", open))
        assertFalse(ToolSelector.readsOpenFile("how big is this file", open))
        assertFalse(ToolSelector.readsOpenFile("find my other invoice", open))
        assertFalse(ToolSelector.readsOpenFile("print it", open))
        assertFalse(ToolSelector.readsOpenFile("who is sending the budget", FilyScreen()))
    }
}
