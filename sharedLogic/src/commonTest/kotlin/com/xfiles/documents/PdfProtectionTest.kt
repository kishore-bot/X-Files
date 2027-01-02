package com.xfiles.documents

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PdfProtectionTest {
    @Test
    fun restrictionsAreNamedOnlyWhenTheFileHasThem() {
        assertEquals(
            "Password protection kept. The result opens with the password you entered.",
            PdfProtectionOutcome.OwnerPasswordOpens.statusLine(restrictionsKept = false),
        )
        assertEquals(
            "Restrictions kept. The result opens with the password you entered.",
            PdfProtectionOutcome.OwnerPasswordOpens.statusLine(restrictionsKept = true),
        )
    }

    @Test
    fun nothingIsSaidAboutAFileThatWasNeverProtected() {
        assertNull(PdfProtectionOutcome.NotProtected.statusLine(restrictionsKept = false))
    }
}
