package com.xfiles.fily

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExpiryDatesTest {
    private val today = ExpiryDates.epochDay("2026-12-23")!!

    private fun find(text: String) = ExpiryDates.find(listOf(FilyPassage(text, 1)), today)
    private fun dates(text: String) = find(text).map { ExpiryDates.iso(it.day) }

    @Test
    fun readsTheUsualDateFormats() {
        assertEquals(listOf("2027-04-03"), dates("Date of expiry: 3 April 2027"))
        assertEquals(listOf("2027-04-03"), dates("Expires on April 3rd, 2027."))
        assertEquals(listOf("2027-04-03"), dates("Valid until 03-Apr-2027"))
        assertEquals(listOf("2027-04-23"), dates("Expiry Date 23/04/2027"))
        assertEquals(listOf("2027-04-23"), dates("Valid till: 2027-04-23"))
        assertEquals(listOf("2027-04-23"), dates("Expiry 04/23/2027"))
    }

    @Test
    fun aMonthLastsToItsEnd() {
        assertEquals(listOf("2027-03-31"), dates("Valid thru March 2027"))
        assertEquals(listOf("2028-02-29"), dates("Best before Feb 2028"))
    }

    @Test
    fun marksDatesThatCouldBeMonthFirst() {
        assertTrue(find("Expiry 03/04/2027").single().ambiguous)
        assertFalse(find("Expiry 23/04/2027").single().ambiguous)
        assertFalse(find("Expiry 04/04/2027").single().ambiguous)
    }

    @Test
    fun ignoresIssueAndBirthDates() {
        assertEquals(emptyList(), dates("Date of issue: 3 April 2027"))
        assertEquals(emptyList(), dates("Invoice date 3 April 2027"))
        assertEquals(listOf("2030-02-02"), dates("Date of birth 1 Jan 1990 Date of expiry 2 Feb 2030"))
        assertEquals(emptyList(), dates("Expiry: see card. Date of issue: 3 April 2027"))
    }

    @Test
    fun readsATwoColumnHeader() {
        assertEquals(listOf("2027-06-14"), dates("Date of issue  Date of expiry\n15/06/2017  14/06/2027"))
    }

    @Test
    fun takesTheEndOfARange() {
        assertEquals(listOf("2027-04-30"), dates("Valid from 1 May 2026 to 30 April 2027"))
        assertEquals(listOf("2027-04-30"), dates("Validity: 01/05/2026 - 30/04/2027"))
    }

    @Test
    fun aCountedPeriodIsNotADate() {
        assertEquals(emptyList(), dates("The offer expires 30 days from 3 January 2027"))
    }

    @Test
    fun tellsDueFromExpired() {
        val bill = find("Bill date 1 Jan 2027. Due date: 15 Jan 2027").single()
        assertEquals(ExpiryKind.Due, bill.kind)
        assertEquals("2027-01-15", ExpiryDates.iso(bill.day))
    }

    @Test
    fun putsDatesStillAheadFirst() {
        assertEquals(
            listOf("2027-01-15", "2028-01-15", "2020-01-15"),
            dates("Expiry 15 Jan 2028. Renewed twice. Expiry 15 Jan 2020. Due by 15 Jan 2027."),
        )
    }

    @Test
    fun rejectsDatesThatDoNotExist() {
        assertNull(ExpiryDates.epochDay(2027, 2, 29))
        assertEquals(emptyList(), dates("Expiry 31 April 2027"))
        assertEquals("3 April 2027", ExpiryDates.spoken(ExpiryDates.epochDay(2027, 4, 3)!!))
    }
}
