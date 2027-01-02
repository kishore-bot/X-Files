package com.xfiles.documents.media

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AviHeaderTest {
    private fun chunk(name: String, body: ByteArray, size: Int = body.size): ByteArray =
        name.encodeToByteArray() + ByteArray(4) { (size ushr (8 * it)).toByte() } + body

    private fun list(name: String, vararg chunks: ByteArray): ByteArray =
        chunk("LIST", chunks.fold(name.encodeToByteArray()) { all, next -> all + next })

    private val main = chunk("avih", ByteArray(56))
    private val stream = chunk("strh", ByteArray(56))
    private val pad = ByteArray(1)

    private fun corrected(header: ByteArray): ByteArray = header.copyOf().also { AviHeader.countPadding(it, 0, it.size) }

    @Test
    fun paddingAfterAnOddTrackNameIsCounted() {
        val french = "French\u0000".encodeToByteArray()
        val header = main + list("strl", stream, chunk("strn", french) + pad, chunk("JUNK", ByteArray(4))) + list("odml", main)
        val expected = main + list("strl", stream, chunk("strn", french + pad), chunk("JUNK", ByteArray(4))) + list("odml", main)
        assertContentEquals(expected, corrected(header))
    }

    @Test
    fun evenChunksStayAsTheyAre() {
        val header = main + list("strl", stream, chunk("strn", "Hindi\u0000".encodeToByteArray()))
        assertContentEquals(header, corrected(header))
    }

    @Test
    fun aMissingPaddingByteIsNotInvented() {
        val header = main + list("strl", chunk("strn", "abc".encodeToByteArray()), chunk("JUNK", ByteArray(4)))
        assertContentEquals(header, corrected(header))
    }

    @Test
    fun damagedSizesAreLeftAlone() {
        for (size in listOf(-1, Int.MAX_VALUE, 99)) {
            val header = main + chunk("strn", ByteArray(3), size)
            assertContentEquals(header, corrected(header))
        }
    }

    @Test
    fun onlyBytesInsideTheGivenRangeChange() {
        val odd = chunk("strn", "abc".encodeToByteArray()) + pad
        val bytes = odd + main + odd
        AviHeader.countPadding(bytes, odd.size, main.size)
        assertContentEquals(odd + main + odd, bytes)
    }

    @Test
    fun onlyTheHeaderListIsRecognised() {
        assertTrue(AviHeader.isHeaderBody(main, 0, main.size))
        assertFalse(AviHeader.isHeaderBody(stream, 0, stream.size))
        assertFalse(AviHeader.isHeaderBody(main, 0, 8))
        assertFalse(AviHeader.isHeaderBody(main, main.size - 2, 20))
    }
}
