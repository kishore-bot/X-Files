package com.xfiles.feedback

/** What is wrong with a Fily reply, as the user picks it. */
enum class ReplyProblem(val label: String) {
    Harmful("Offensive or harmful"),
    Wrong("Wrong or misleading"),
    Other("Something else"),
}

/** The request and the reply, as the user sees them. They can quote a document. */
data class ReplyWords(val request: String, val reply: String)

/**
 * A report about one Fily reply. [words] is null unless the user chose to include them.
 * It is stored as [FeedbackCategory.Other], which the cloud rules already accept; the first line tells it apart.
 */
fun replyReport(problem: ReplyProblem, model: String, words: ReplyWords?): FeedbackReport = FeedbackReport(
    category = FeedbackCategory.Other,
    message = buildString {
        append("Fily reply report\nProblem: ").append(problem.label).append("\nModel: ").append(model)
        if (words != null) {
            append("\nRequest: ").append(words.request.upTo(MAX_REQUEST))
            append("\nReply: ").append(words.reply.upTo(MAX_REPLY))
        }
    },
    environment = null,
)

/** At most [max] characters, without splitting an emoji in half. */
private fun String.upTo(max: Int): String = take(max).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }

/** Together with the lines above, these stay under [FeedbackRules.MAX_MESSAGE_LENGTH]. */
private const val MAX_REQUEST = 300
private const val MAX_REPLY = 1_400
