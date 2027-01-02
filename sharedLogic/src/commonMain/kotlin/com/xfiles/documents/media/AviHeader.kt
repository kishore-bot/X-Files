package com.xfiles.documents.media

/**
 * Corrects an AVI header for readers that forget its padding.
 *
 * A chunk with an odd size is followed by one zero byte that its size leaves out. Media3 doesn't skip that byte, so it
 * reads the rest of the header one byte off and refuses the file. Track names are where odd sizes turn up, such as
 * "French" with its closing zero. Counting the padding in the chunk's size gives every reader the same layout.
 */
object AviHeader {
    private const val CHUNK_HEADER = 8
    private const val MAX_DEPTH = 8
    private val MAIN_HEADER = "avih".encodeToByteArray()
    private val LIST = "LIST".encodeToByteArray()

    /** True when [length] bytes from [offset] are the body of the header list, which always starts with "avih". */
    fun isHeaderBody(bytes: ByteArray, offset: Int, length: Int): Boolean =
        length > CHUNK_HEADER && bytes.matches(MAIN_HEADER, offset)

    /** Makes the odd chunk sizes between [offset] and [offset] + [length] even, in place. */
    fun countPadding(bytes: ByteArray, offset: Int, length: Int) = countPadding(bytes, offset, offset + length, depth = 0)

    private fun countPadding(bytes: ByteArray, start: Int, end: Int, depth: Int) {
        var at = start
        while (end - at > CHUNK_HEADER) {
            val body = at + CHUNK_HEADER
            val size = bytes.readInt(at + 4)
            if (size < 0 || size > end - body) return
            if (size >= 4 && depth < MAX_DEPTH && bytes.matches(LIST, at)) countPadding(bytes, body + 4, body + size, depth + 1)
            at = body + size
            // Some writers leave the padding out; then the next chunk's name starts here, and that is never a zero.
            if (size % 2 == 1 && at < end && bytes[at] == 0.toByte()) {
                bytes.writeInt(body - 4, size + 1)
                at++
            }
        }
    }

    private fun ByteArray.matches(name: ByteArray, at: Int): Boolean =
        at >= 0 && at + name.size <= size && name.indices.all { this[at + it] == name[it] }

    private fun ByteArray.readInt(at: Int): Int =
        (0..3).fold(0) { value, index -> value or ((this[at + index].toInt() and 0xff) shl (8 * index)) }

    private fun ByteArray.writeInt(at: Int, value: Int) {
        for (index in 0..3) this[at + index] = (value ushr (8 * index)).toByte()
    }
}
