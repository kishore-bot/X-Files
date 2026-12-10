package com.xfiles.documents.code

import kotlin.test.Test
import kotlin.test.assertEquals

class CodeFoldingTest {
    @Test
    fun foldsNestedShellLoopsWithoutCountingAnInlineLoop() {
        val lines = listOf(
            "for abi in arm64-v8a x86_64; do",
            "  for item in one two; do echo item; done",
            "  while ready",
            "  do",
            "    work",
            "  done",
            "done # ABIs",
        )
        assertEquals(
            listOf(CodeFold(0, 6, 6, FoldKind.Block), CodeFold(2, 5, 5, FoldKind.Block)),
            CodeFolding.regions(lines, "sh"),
        )
        assertEquals(emptyList(), CodeFolding.regions(lines, "kt"))
    }
}
