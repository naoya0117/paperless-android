package com.naoya0117.paperless.core.network.internal.http

import com.naoya0117.paperless.core.model.ChatChunk
import com.naoya0117.paperless.core.model.ChatReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.InputStreamReader

class ChatStreamTest {
    @Test
    fun `keeps characters split across reads intact`() {
        val answer = "請求書の合計は 12,345 円です。"

        val chunks = chunksOf(answer)

        assertEquals(answer, textOf(chunks))
        assertTrue("one byte per read must produce several chunks", chunks.size > 1)
        assertTrue("no byte may be decoded on its own", "�" !in textOf(chunks))
    }

    @Test
    fun `finds the trailer even when it is split across reads`() {
        val body = "Answer$DELIMITER{\"references\":[{\"id\":7,\"title\":\"Invoice\"}]}"

        val chunks = chunksOf(body)

        assertEquals("Answer", textOf(chunks))
        assertTrue("the trailer must never reach the reader", "__PAPERLESS" !in textOf(chunks))
        assertEquals(listOf(ChatReference(7, "Invoice")), (chunks.last() as ChatChunk.References).documents)
    }

    @Test
    fun `emits held back text that turns out not to be the trailer`() {
        // Blank lines inside the answer, an answer ending in one, and a delimiter one character short.
        val answers =
            listOf(
                "Line one\n\nLine two",
                "Ends with a blank line\n\n",
                "Almost\n\n__PAPERLESS_CHAT_METADATA",
            )

        for (answer in answers) {
            for (slow in listOf(true, false)) {
                val chunks = chunksOf(answer, slow)
                assertEquals(answer, textOf(chunks))
                assertTrue(answer, chunks.none { it is ChatChunk.References })
            }
        }
    }

    @Test
    fun `a trailer it cannot read costs the references, not the answer`() {
        val chunks = chunksOf("Answer$DELIMITER{\"references\": [{\"id\":")

        assertEquals("Answer", textOf(chunks))
        assertTrue(chunks.none { it is ChatChunk.References })
    }

    @Test
    fun `reports no references without a trailer or with an empty one`() {
        val bodies =
            mapOf(
                "Just an answer" to "Just an answer",
                "Answer$DELIMITER{\"references\":[]}" to "Answer",
                "Answer$DELIMITER{}" to "Answer",
                "Answer$DELIMITER" to "Answer",
            )

        for ((body, expected) in bodies) {
            val chunks = chunksOf(body)
            assertEquals(body, expected, textOf(chunks))
            assertTrue(body, chunks.none { it is ChatChunk.References })
        }
    }

    private fun chunksOf(
        body: String,
        slow: Boolean = true,
    ): List<ChatChunk> {
        val bytes = body.toByteArray()
        val stream = if (slow) OneByteAtATime(bytes) else ByteArrayInputStream(bytes)
        return ChatStream(InputStreamReader(stream, Charsets.UTF_8)).chunks().toList()
    }

    private fun textOf(chunks: List<ChatChunk>) = chunks.filterIsInstance<ChatChunk.Text>().joinToString("") { it.text }

    /** Splits every multi-byte character and the delimiter across reads, as a slow connection would. */
    private class OneByteAtATime(
        private val bytes: ByteArray,
    ) : InputStream() {
        private var position = 0

        override fun read(): Int = if (position < bytes.size) bytes[position++].toInt() and 0xFF else -1

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (len == 0) return 0
            if (position >= bytes.size) return -1
            b[off] = bytes[position++]
            return 1
        }
    }

    private companion object {
        const val DELIMITER = "\n\n__PAPERLESS_CHAT_METADATA__"
    }
}
