package com.naoya0117.paperless.core.model

import java.time.LocalDate

/**
 * What the server's language model proposes for a document (`GET /api/documents/<id>/ai_suggestions/`),
 * as opposed to [DocumentSuggestions], which comes from the stored matching rules. The IDs are labels
 * that already exist on the server; names the model invented are not offered.
 */
data class AiSuggestions(
    /** `null` if the model proposed no title. */
    val title: String?,
    val correspondentIds: List<Long>,
    val tagIds: List<Long>,
    val documentTypeIds: List<Long>,
    val storagePathIds: List<Long>,
    val dates: List<LocalDate>,
) {
    val isEmpty: Boolean
        get() =
            title == null &&
                correspondentIds.isEmpty() &&
                tagIds.isEmpty() &&
                documentTypeIds.isEmpty() &&
                storagePathIds.isEmpty() &&
                dates.isEmpty()
}

/** A document a chat answer drew on. */
data class ChatReference(
    val id: Long,
    val title: String,
)

/** One piece of a streamed chat answer. */
sealed interface ChatChunk {
    /** Answer text to append to what came before. */
    data class Text(
        val text: String,
    ) : ChatChunk

    /** The documents the answer drew on; arrives once, after the text. */
    data class References(
        val documents: List<ChatReference>,
    ) : ChatChunk
}

/** The longest question the server accepts (`ChatStreamingSerializer.q`). */
const val MAX_CHAT_QUESTION_LENGTH: Int = 4000
