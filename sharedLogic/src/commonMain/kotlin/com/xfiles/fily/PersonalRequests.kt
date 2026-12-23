package com.xfiles.fily

/** A request about the user's own reminders or notes, recognised by rules before the model. */
internal sealed interface PersonalRequest {
    data class Remember(val note: String) : PersonalRequest
    /** Blank [about] means every note. */
    data class Forget(val about: String) : PersonalRequest
    data class Recall(val about: String) : PersonalRequest
    /** For the open file. */
    data object SetReminder : PersonalRequest
    /** "Remind me to call mom": Fily has no such reminders and says so. */
    data object OtherReminder : PersonalRequest
    data class ListReminders(val period: Period) : PersonalRequest
    /** "What expires this month?": the reminders, unless an open file could be meant. */
    data class Expiring(val period: Period) : PersonalRequest
    /** Blank [about] means every reminder. */
    data class CancelReminder(val about: String) : PersonalRequest
    data object FindExpiries : PersonalRequest
}

internal enum class Period { Any, Week, Soon, Month, NextMonth, Year }

internal object PersonalRequests {
    private val lead = Regex("""^(?:hey |okay |ok )?(?:fily[, ]+)?(?:(?:can|could) you )?(?:please )?""", RegexOption.IGNORE_CASE)
    private val tail = Regex("""(?:[,\s]+please)?[\s.?!]*$""", RegexOption.IGNORE_CASE)

    private val remember = Regex("""^remember(?: that| this)?[:,]? (.+)$""", RegexOption.IGNORE_CASE)
    private val pointing = Regex("""^(?:this|that|it|the|my)?\s?(?:page|place|position|file|document|one|sheet|slide)?$""", RegexOption.IGNORE_CASE)
    private val recallAll = Regex("""^what (?:do you (?:remember|know about me)|did i (?:tell|ask) you(?: to remember)?|have i told you)(?: about (.+))?$""")
    private val forget = Regex("""^forget (?:that |about |what i (?:said|told you) about )*(.+)$""")
    private val everything = Regex("""^(?:everything|all|it all|all (?:of )?(?:it|my notes|the notes)|what i (?:said|told you))$""")
    private val nothing = Regex("""^(?:it|that|this|about it)$""")

    private val reminder = Regex("""^(?:set |add |create |make )?(?:an? )?remind(?:er)?\b(.*)$""")
    private val dated = Regex("""\b(?:expir\w*|due|renew\w*|valid)\b""")
    private val pointed = Regex("""\b(?:this|it|file|document)\b""")
    private val task = Regex("""^ ?(?:me )?to \w+""")
    private val listReminders = Regex("""^(?:(?:show|list|open|see|what are|do i have)(?: me)? )?(?:all |any |my |the |upcoming )*reminders$""")
    private val expiring = Regex(
        """^(?:(?:show|list)(?: me)? )?(?:what|which|anything|is anything|do i have anything)(?: files?| documents?| bills?)?(?:'s|s| is| are| will)? ?(?:expires?|expiring|due)( soon| this week| in the next week| this month| next month| this year)?$""",
    )
    private val cancel = Regex("""^(?:cancel|delete|remove|clear) (?:(?:all|my|the|every) )*reminders?(?: (?:for|about|on))?(?: (?:the |my )?(.+))?$""")
    private val findExpiries = Regex(
        """^(?:find|look for|search(?: for)?|check(?: for)?|scan(?: for)?)(?: (?:my|all) (?:files|documents) for)?(?: all| any| the| my)* (?:expiry|expiration|expiring|due|renewal) ?(?:dates?|files?|documents?|bills?)?(?: (?:in|on|from) (?:all )?(?:my |the )?(?:files|documents|library|phone))?$""",
    )

    fun parse(request: String): PersonalRequest? {
        val said = request.trim().replace(lead, "").replace(tail, "").replace('’', '\'').trim()
        val text = said.lowercase().replace(Regex(""" +"""), " ")
        remember.find(said)?.let { match ->
            val note = match.groupValues[1].trim()
            return if (pointing.matches(note)) null else PersonalRequest.Remember(note)
        }
        recallAll.find(text)?.let { return PersonalRequest.Recall(it.groupValues[1]) }
        forget.find(text)?.let { match ->
            val about = match.groupValues[1]
            return when {
                everything.matches(about) -> PersonalRequest.Forget("")
                nothing.matches(about) -> null
                else -> PersonalRequest.Forget(about)
            }
        }
        cancel.find(text)?.let { return PersonalRequest.CancelReminder(it.groupValues[1]) }
        if (listReminders.matches(text)) return PersonalRequest.ListReminders(Period.Any)
        reminder.find(text)?.let { match ->
            val rest = match.groupValues[1]
            return if (rest.isBlank() || rest == " me" || dated.containsMatchIn(rest) || (pointed.containsMatchIn(rest) && !task.containsMatchIn(rest))) {
                PersonalRequest.SetReminder
            } else {
                PersonalRequest.OtherReminder
            }
        }
        if (findExpiries.matches(text)) return PersonalRequest.FindExpiries
        expiring.find(text)?.let { match ->
            return PersonalRequest.Expiring(
                when (match.groupValues[1].trim()) {
                    "soon" -> Period.Soon
                    "this week", "in the next week" -> Period.Week
                    "this month" -> Period.Month
                    "next month" -> Period.NextMonth
                    "this year" -> Period.Year
                    else -> Period.Any
                },
            )
        }
        return null
    }

    private val yes = Regex("""^(?:yes|yeah|yep|yup|sure|ok|okay|correct|right|do it|set it|remind me|that's right|yes please|please do|go ahead)(?:[ ,]+(?:please|remind me|do it|set it|that's right|correct))?$""")
    private val no = Regex("""^(?:no|nope|no thanks|no thank you|cancel|don't|not now|wrong|that's wrong|never ?mind)$""")
    private val all = Regex("""^(?:yes )?(?:remind me (?:about |of |for )?)?(?:all|both|all of them|both of them|everything)$""")
    private val which = Regex("""^(?:remind me (?:about |of |for )?)?(?:the )?(?:number )?(first|second|third|fourth|fifth|last|one|two|three|four|five|[1-9])(?: one| file| date)?$""")
    private val positions = listOf(
        setOf("first", "one", "1"), setOf("second", "two", "2"), setOf("third", "three", "3"), setOf("fourth", "four", "4"), setOf("fifth", "five", "5"),
    )

    fun isYes(request: String): Boolean = yes.matches(request.trim().lowercase().replace('’', '\'').trimEnd('.', '!', '?', ' '))

    /** The answer to "should I remind you?" for [count] choices: the chosen indices, none for no, null for something else. */
    fun answer(request: String, count: Int): List<Int>? {
        val text = request.trim().lowercase().replace('’', '\'').trimEnd('.', '!', '?', ' ')
        if (no.matches(text)) return emptyList()
        if (all.matches(text)) return (0 until count).toList()
        if (yes.matches(text)) return if (count == 1) listOf(0) else null
        val word = which.find(text)?.groupValues?.get(1) ?: return null
        val index = if (word == "last") count - 1 else positions.indexOfFirst { word in it }
        return if (index in 0 until count) listOf(index) else null
    }
}
