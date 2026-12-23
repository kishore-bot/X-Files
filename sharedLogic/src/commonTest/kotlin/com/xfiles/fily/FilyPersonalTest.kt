package com.xfiles.fily

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class FilyPersonalTest {
    private val store = mutableMapOf<String, String>()
    private val preferences = object : FilyPreferences {
        override fun get(key: String) = store[key]
        override fun put(key: String, value: String) { store[key] = value }
    }
    private val memory = FilyMemory(preferences)
    private val reminders = FilyReminders(preferences)
    private val access = AssistantAccess(preferences).apply {
        setEnabled(true)
        setContentAccess(true)
    }
    private val today = day("2026-12-07")

    private fun day(iso: String) = ExpiryDates.epochDay(iso)!!

    private fun session(texts: Map<String, String>, open: String? = null): FilySession {
        val files = texts.keys.map { FilyDocument(it, "$it.pdf", 10, modifiedAt = 1_000) }
        val documents = object : FilyDocuments {
            override fun all() = files
            override fun recent() = files
            override fun resolve(id: String) = files.find { it.id == id }
            override suspend fun text(id: String, limit: Int) =
                texts[id]?.let { FilyExcerpt(it, truncated = false, pageStarts = listOf(0)) }
            override suspend fun searchContent(query: String, limit: Int) = files.filter { texts.getValue(it.id).contains(query, ignoreCase = true) }
        }
        return FilySession(
            complete = { _, _ -> error("Reminders and notes should be answered without the model") },
            tools = ToolExecutor(access, documents, ReaderControl(), { FilyHandoff.Accepted }),
            access = access,
            today = { "2026-12-07" },
            personal = FilyPersonal(memory, reminders),
        ).apply { openDocumentId = open }
    }

    @Test
    fun setsAReminderOnlyAfterAYes() = runTest {
        val fily = session(mapOf("passport" to "Name A B. Date of expiry: 3 April 2027"), open = "passport")
        val offer = fily.ask("Remind me before this expires")
        assertTrue("3 April 2027" in offer && "Date of expiry" in offer, offer)
        assertEquals(emptyList(), reminders.all.value)
        fily.ask("yes")
        val saved = reminders.all.value.single()
        assertEquals("passport", saved.documentId)
        assertEquals(day("2027-04-03"), saved.day)
        // Saved for the next start too.
        assertEquals(listOf(saved), FilyReminders(preferences).all.value)
    }

    @Test
    fun aNoSetsNothing() = runTest {
        val fily = session(mapOf("passport" to "Date of expiry: 3 April 2027"), open = "passport")
        fily.ask("remind me before this expires")
        fily.ask("no")
        assertEquals(emptyList(), reminders.all.value)
    }

    @Test
    fun asksWhichDateWhenThereAreSeveral() = runTest {
        val fily = session(mapOf("policy" to "Renewal date 1 March 2027. Policy expires 3 April 2027."), open = "policy")
        fily.ask("set a reminder for this")
        assertTrue("Which one" in fily.ask("yes"))
        assertEquals(emptyList(), reminders.all.value)
        fily.ask("the second one")
        assertEquals(listOf(day("2027-04-03")), reminders.all.value.map(Reminder::day))
    }

    @Test
    fun neverOffersAnExpiredDate() = runTest {
        val fily = session(mapOf("card" to "Valid until 3 April 2020"), open = "card")
        assertTrue("expired on 3 April 2020" in fily.ask("remind me before this expires"))
    }

    @Test
    fun findsExpiryDatesAcrossTheLibrary() = runTest {
        val fily = session(mapOf("passport" to "Date of expiry: 3 April 2027", "bill" to "Due date 20 Dec 2026", "notes" to "Nothing here"))
        val reply = fily.ask("find expiry dates")
        assertTrue("1. bill" in reply && "2. passport" in reply, reply)
        fily.ask("all")
        assertEquals(listOf("bill", "passport"), reminders.all.value.map(Reminder::documentId))
        assertTrue("bill" in fily.ask("what's due this month?"))
    }

    @Test
    fun staysOutOfFilesWhenContentAccessIsOff() = runTest {
        access.setContentAccess(false)
        val fily = session(mapOf("passport" to "Date of expiry: 3 April 2027"), open = "passport")
        assertTrue("Access to file contents" in fily.ask("remind me before this expires"))
    }

    @Test
    fun remembersRecallsAndForgets() = runTest {
        val fily = session(emptyMap())
        fily.ask("Remember that my passport is in the blue folder")
        assertEquals(listOf("my passport is in the blue folder"), memory.notes.value)
        assertTrue("blue folder" in fily.ask("Where is my passport?"))
        assertTrue("blue folder" in fily.ask("what do you remember"))
        fily.ask("forget about my passport")
        assertEquals(1, memory.notes.value.size)
        fily.ask("yes")
        assertEquals(emptyList(), memory.notes.value)
    }

    @Test
    fun aNoteAnswersOnlyTheQuestionItIsAbout() = runTest {
        memory.add("my passport is in the blue folder")
        memory.add("the wifi password is tulip42")
        val personal = FilyPersonal(memory, reminders)
        val nothing = object : FilyDocuments {
            override fun all() = emptyList<FilyDocument>()
            override fun recent() = emptyList<FilyDocument>()
            override fun resolve(id: String): FilyDocument? = null
            override suspend fun text(id: String, limit: Int): FilyExcerpt? = null
        }
        val tools = ToolExecutor(access, nothing, ReaderControl(), { FilyHandoff.Accepted })
        suspend fun ask(request: String) = personal.answer(request, null, today, true, tools) {}
        for (request in listOf(
            "what is my passport number?", "what does my passport say?", "which file is my passport?", "when does my passport expire?",
        )) {
            assertNull(ask(request), request)
        }
        assertTrue("blue folder" in ask("where is my passport?").orEmpty())
        assertTrue("tulip42" in ask("what is my wifi password?").orEmpty())
    }

    @Test
    fun anotherRequestDropsTheQuestion() = runTest {
        val fily = session(emptyMap())
        fily.ask("remember the spare key is with Sam")
        fily.ask("forget everything")
        fily.ask("what do you remember")
        assertNull(PersonalRequests.parse("yes"))
        assertEquals(1, memory.notes.value.size)
    }

    @Test
    fun showsEachNoticeOnce() {
        reminders.add("passport", "passport.pdf", day("2027-04-03"), ExpiryKind.Expires, today)
        assertEquals(emptyList(), reminders.dueNotices(today))
        for (date in listOf("2027-03-04", "2027-03-27", "2027-04-02", "2027-04-03")) {
            val due = reminders.dueNotices(day(date))
            assertEquals(1, due.size, date)
            reminders.markNoticed(due, day(date))
            assertEquals(emptyList(), reminders.dueNotices(day(date)), date)
        }
        assertEquals(emptyList(), reminders.dueNotices(day("2027-05-01")))
    }

    @Test
    fun aReminderSetLateSkipsThePastNotices() {
        reminders.add("bill", "bill.pdf", today + 5, ExpiryKind.Due, today)
        assertEquals(emptyList(), reminders.dueNotices(today))
        assertEquals(1, reminders.dueNotices(today + 4).size)
    }

    @Test
    fun leavesOtherRequestsAlone() {
        for (request in listOf(
            "when does this expire", "what is the due date", "remember this page", "open the passport", "next page",
            "delete this file", "find my passport", "forget it", "what is the total",
        )) {
            assertNull(PersonalRequests.parse(request), request)
        }
        assertIs<PersonalRequest.OtherReminder>(PersonalRequests.parse("remind me to call the bank"))
        assertIs<PersonalRequest.SetReminder>(PersonalRequests.parse("Hey Fily, please remind me before it expires."))
        assertEquals(PersonalRequest.CancelReminder("passport"), PersonalRequests.parse("cancel the reminder for my passport"))
        assertEquals(PersonalRequest.CancelReminder(""), PersonalRequests.parse("delete all my reminders"))
        assertEquals(PersonalRequest.ListReminders(Period.Any), PersonalRequests.parse("show my reminders"))
        assertEquals(PersonalRequest.Expiring(Period.Month), PersonalRequests.parse("what expires this month?"))
    }
}
