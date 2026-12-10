package com.xfiles.feedback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReplyReportTest {
    @Test
    fun leavesTheWordsOutUnlessTheyAreGiven() {
        val report = replyReport(ReplyProblem.Wrong, "model.gguf", words = null)

        assertEquals("Fily reply report\nProblem: Wrong or misleading\nModel: model.gguf", report.message)
        assertNull(report.environment)
    }

    @Test
    fun includesTheWordsWhenTheyAreGiven() {
        val report = replyReport(ReplyProblem.Harmful, "model.gguf", ReplyWords("What is due?", "Nothing."))

        assertTrue(report.message.endsWith("\nRequest: What is due?\nReply: Nothing."))
    }

    @Test
    fun longWordsStayWithinTheCloudLimit() {
        val long = "a" + "😀".repeat(2_000)
        val message = replyReport(ReplyProblem.Other, "Fily-EzFiles-700M-Q8_0.gguf", ReplyWords(long, long)).message

        assertTrue(message.length <= FeedbackRules.MAX_MESSAGE_LENGTH)
        assertFalse(message.last().isHighSurrogate())
    }
}
