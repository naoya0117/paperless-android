package com.naoya0117.paperless.core.network.internal.http

import com.naoya0117.paperless.core.model.ChatChunk
import com.naoya0117.paperless.core.model.ChatReference
import com.naoya0117.paperless.core.network.internal.dto.ChatMetadataDto
import com.naoya0117.paperless.core.network.internal.dto.toModel
import kotlinx.serialization.SerializationException
import java.io.Reader

/**
 * Splits the chat endpoint's body into [ChatChunk]s. The server streams the answer as raw text and, if
 * the answer drew on documents, ends with [DELIMITER] followed by a JSON object of references. That
 * trailer is never part of the answer, so text that could still turn out to be its start is held back
 * until the next read decides.
 *
 * The [Reader] does the character decoding, so a multi-byte character split across network packets stays
 * intact; splitting the bytes would break it.
 */
internal class ChatStream(
    private val reader: Reader,
) {
    /** Reads [reader] to its end; each `next()` blocks until the server sends more. */
    fun chunks(): Sequence<ChatChunk> =
        sequence {
            val buffer = CharArray(BUFFER_SIZE)
            val held = StringBuilder()
            val trailer = StringBuilder()
            var inTrailer = false

            while (true) {
                val read = reader.read(buffer)
                if (read < 0) break
                if (inTrailer) {
                    trailer.appendRange(buffer, 0, read)
                    continue
                }
                held.appendRange(buffer, 0, read)

                val start = held.indexOf(DELIMITER)
                if (start >= 0) {
                    trailer.appendRange(held, start + DELIMITER.length, held.length)
                    val text = held.substring(0, start)
                    held.setLength(0)
                    inTrailer = true
                    if (text.isNotEmpty()) yield(ChatChunk.Text(text))
                    continue
                }

                val keep = partialDelimiterLength(held)
                if (keep < held.length) {
                    val text = held.substring(0, held.length - keep)
                    held.delete(0, held.length - keep)
                    yield(ChatChunk.Text(text))
                }
            }

            // Whatever was held back did not become the delimiter after all: it is ordinary answer text.
            if (held.isNotEmpty()) yield(ChatChunk.Text(held.toString()))
            val references = if (inTrailer) parseReferences(trailer.toString()) else emptyList()
            if (references.isNotEmpty()) yield(ChatChunk.References(references))
        }

    private fun parseReferences(trailer: String): List<ChatReference> =
        try {
            PaperlessJson.decodeFromString(ChatMetadataDto.serializer(), trailer).references.map { it.toModel() }
        } catch (_: SerializationException) {
            // A trailer we cannot read costs the references, never the answer.
            emptyList()
        }

    private companion object {
        /** `src/paperless_ai/chat.py`; the server appends it at most once, after the last text chunk. */
        const val DELIMITER = "\n\n__PAPERLESS_CHAT_METADATA__"
        const val BUFFER_SIZE = 8 * 1024

        /** The length of the longest suffix of [text] that is a prefix of [DELIMITER], or 0 if there is none. */
        fun partialDelimiterLength(text: CharSequence): Int {
            for (length in minOf(text.length, DELIMITER.length - 1) downTo 1) {
                if (text.regionMatches(text.length - length, DELIMITER, 0, length)) return length
            }
            return 0
        }
    }
}
