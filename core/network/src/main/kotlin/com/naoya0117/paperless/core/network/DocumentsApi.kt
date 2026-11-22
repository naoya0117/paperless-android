package com.naoya0117.paperless.core.network

import com.naoya0117.paperless.core.model.AiSuggestions
import com.naoya0117.paperless.core.model.ChatChunk
import com.naoya0117.paperless.core.model.Document
import com.naoya0117.paperless.core.model.DocumentDraft
import com.naoya0117.paperless.core.model.DocumentMetadata
import com.naoya0117.paperless.core.model.DocumentQuery
import com.naoya0117.paperless.core.model.DocumentSuggestions
import com.naoya0117.paperless.core.model.DocumentUpload
import com.naoya0117.paperless.core.model.HistoryEntry
import com.naoya0117.paperless.core.model.MAX_CHAT_QUESTION_LENGTH
import com.naoya0117.paperless.core.model.Note
import com.naoya0117.paperless.core.model.Page
import kotlinx.coroutines.flow.Flow

public interface DocumentsApi {
    /**
     * A page beyond the last one (e.g. after deletions while scrolling) is returned empty.
     * @throws PaperlessException.Http.BadRequest e.g. for an invalid advanced query or custom field query
     */
    public suspend fun list(query: DocumentQuery = DocumentQuery()): Page<Document>

    /** The full document, including the complete content. */
    public suspend fun get(id: Long): Document

    /**
     * Changes [current] to [draft], sending only what differs (see [LabelApi.update]). Returns [current]
     * without a request if nothing differs. The server applies the tag hierarchy, so the result may have
     * more or fewer tags than the draft (adding a child tag adds its parents; removing a parent removes
     * its children).
     */
    public suspend fun update(
        current: Document,
        draft: DocumentDraft,
    ): Document

    /** Moves the document to the trash (restorable until the server empties it). */
    public suspend fun delete(id: Long)

    /** Opens a file of the document for streaming; the caller must close the result. */
    public suspend fun openFile(
        id: Long,
        kind: DocumentFileKind,
    ): DocumentFile

    /** @return all notes of the document after adding, oldest first */
    public suspend fun addNote(
        documentId: Long,
        text: String,
    ): List<Note>

    /** @return the remaining notes, oldest first */
    public suspend fun deleteNote(
        documentId: Long,
        noteId: Long,
    ): List<Note>

    public suspend fun metadata(id: Long): DocumentMetadata

    public suspend fun suggestions(id: Long): DocumentSuggestions

    /**
     * What the server's language model proposes for the document (`GET /api/documents/<id>/ai_suggestions/`),
     * as opposed to [suggestions], which comes from the stored matching rules. Waiting for the model can
     * take a minute or more.
     *
     * @throws PaperlessException.Http.BadRequest if the server has AI turned off (no errors are given) or
     *   its AI configuration is invalid (key `ai`)
     * @throws PaperlessException.Http.Forbidden without the `change_document` permission
     * @throws PaperlessException.Http.ServerError 503 if the model did not answer in time, 502 if the
     *   model's backend rejected the request (Paperless-ngx 3.5.1 and newer)
     */
    public suspend fun aiSuggestions(id: Long): AiSuggestions

    /**
     * Asks the server's language model about one document, or about every document the user may view when
     * [documentId] is `null` (`POST /api/documents/chat/`). Collecting the flow runs the request; cancelling
     * the collector ends it.
     *
     * The answer is streamed as [ChatChunk.Text] pieces to append to each other, followed by one
     * [ChatChunk.References] if the answer drew on documents. The server reports its own failures as an
     * ordinary answer ("Sorry, something went wrong…"), so there is nothing to catch for those.
     *
     * @throws IllegalArgumentException (from this call, not the flow) if [question] is blank or longer
     *   than [MAX_CHAT_QUESTION_LENGTH]
     * @throws PaperlessException.Http.BadRequest if the server has AI turned off, or does not know the
     *   document (no errors are given in either case)
     * @throws PaperlessException.Http.Forbidden without the `view_document` permission
     */
    public fun chat(
        question: String,
        documentId: Long? = null,
    ): Flow<ChatChunk>

    /** Newest first. */
    public suspend fun history(id: Long): List<HistoryEntry>

    /** The archive serial number the next document would get. */
    public suspend fun nextArchiveSerialNumber(): Long

    /**
     * Uploads a file for consumption. The document is created asynchronously: wait for the returned task
     * with [TasksApi.awaitCompletion] to get the document ID or the failure.
     *
     * @return the consume task's ID
     * @throws PaperlessException.Http.BadRequest e.g. for an unsupported file type (key `document`)
     */
    public suspend fun upload(
        content: UploadContent,
        metadata: DocumentUpload = DocumentUpload(),
        progress: UploadProgress? = null,
    ): String
}
