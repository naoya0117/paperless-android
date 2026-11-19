package com.naoya0117.paperless.core.network.internal.api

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
import com.naoya0117.paperless.core.model.chatLength
import com.naoya0117.paperless.core.network.DocumentFile
import com.naoya0117.paperless.core.network.DocumentFileKind
import com.naoya0117.paperless.core.network.DocumentsApi
import com.naoya0117.paperless.core.network.PaperlessException
import com.naoya0117.paperless.core.network.UploadContent
import com.naoya0117.paperless.core.network.UploadProgress
import com.naoya0117.paperless.core.network.internal.dto.ChatRequestDto
import com.naoya0117.paperless.core.network.internal.dto.NoteDto
import com.naoya0117.paperless.core.network.internal.dto.NoteRequestDto
import com.naoya0117.paperless.core.network.internal.dto.toModel
import com.naoya0117.paperless.core.network.internal.dto.toMultipart
import com.naoya0117.paperless.core.network.internal.dto.toPatchBody
import com.naoya0117.paperless.core.network.internal.dto.toQueryMap
import com.naoya0117.paperless.core.network.internal.http.ChatStream
import com.naoya0117.paperless.core.network.internal.http.UploadRequestBody
import com.naoya0117.paperless.core.network.internal.http.fileNameFromContentDisposition
import com.naoya0117.paperless.core.network.internal.http.toPaperlessException
import com.naoya0117.paperless.core.network.internal.service.AiService
import com.naoya0117.paperless.core.network.internal.service.DocumentService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

internal class DocumentsApiImpl(
    private val service: DocumentService,
    private val ai: AiService,
) : DocumentsApi {
    override suspend fun list(query: DocumentQuery): Page<Document> =
        pageOrEmptyBeyondEnd(query.page) { service.list(query.toQueryMap()) }.toModel { parsing { it.toModel() } }

    override suspend fun get(id: Long): Document = parsing { service.get(id).toModel() }

    override suspend fun update(
        current: Document,
        draft: DocumentDraft,
    ): Document {
        val body = draft.toPatchBody(current)
        if (body.isEmpty()) return current
        // The response carries `permissions` instead of `user_can_change`; a successful PATCH proves the right.
        return parsing { service.update(current.id, body).toModel() }.copy(userCanChange = true)
    }

    override suspend fun delete(id: Long) = service.delete(id)

    override suspend fun openFile(
        id: Long,
        kind: DocumentFileKind,
    ): DocumentFile {
        val (path, original) =
            when (kind) {
                DocumentFileKind.THUMBNAIL -> "thumb" to null
                DocumentFileKind.PREVIEW -> "preview" to null
                DocumentFileKind.DOWNLOAD -> "download" to null
                DocumentFileKind.ORIGINAL -> "download" to true
            }
        val response = service.file(id, path, original)
        val body = response.body() ?: throw PaperlessException.InvalidResponse("empty body")
        try {
            return DocumentFile(
                contentType = body.contentType()?.toString(),
                fileName = fileNameFromContentDisposition(response.headers()["Content-Disposition"]),
                contentLength = body.contentLength().takeIf { it >= 0 },
                stream = body.byteStream(),
            )
        } catch (e: Throwable) {
            body.close() // release the connection; nobody else holds the body yet
            throw e
        }
    }

    override suspend fun addNote(
        documentId: Long,
        text: String,
    ): List<Note> {
        require(text.isNotBlank()) { "A note must not be blank" }
        return parsing { service.addNote(documentId, NoteRequestDto(text)).toNotes() }
    }

    override suspend fun deleteNote(
        documentId: Long,
        noteId: Long,
    ): List<Note> = parsing { service.deleteNote(documentId, noteId).toNotes() }

    override suspend fun metadata(id: Long): DocumentMetadata = parsing { service.metadata(id).toModel() }

    override suspend fun suggestions(id: Long): DocumentSuggestions = parsing { service.suggestions(id).toModel() }

    override suspend fun aiSuggestions(id: Long): AiSuggestions = parsing { ai.aiSuggestions(id).toModel() }

    override fun chat(
        question: String,
        documentId: Long?,
    ): Flow<ChatChunk> {
        require(question.isNotBlank()) { "A chat question must not be blank" }
        require(question.chatLength() <= MAX_CHAT_QUESTION_LENGTH) {
            "A chat question must be at most $MAX_CHAT_QUESTION_LENGTH characters"
        }
        return channelFlow {
            val call = ai.chat(ChatRequestDto(question, documentId))
            // A blocked socket read ignores coroutine cancellation. Cancelling the call closes the socket,
            // which ends the read; closing the body instead would first drain it, on this very thread.
            invokeOnClose { call.cancel() }
            withContext(Dispatchers.IO) {
                try {
                    val body = call.execute().body() ?: throw PaperlessException.InvalidResponse("empty body")
                    body.use { response ->
                        for (chunk in ChatStream(response.charStream()).chunks()) {
                            coroutineContext.ensureActive()
                            send(chunk)
                        }
                    }
                } catch (e: Throwable) {
                    // The cancel above fails the call too; report that as the cancellation it is, and let
                    // toPaperlessException pass anything that is not a network failure through unchanged.
                    coroutineContext.ensureActive()
                    throw e.toPaperlessException()
                }
            }
        }
    }

    override suspend fun history(id: Long): List<HistoryEntry> =
        parsing { service.history(id).map { it.toModel() } }.sortedByDescending { it.timestamp }

    override suspend fun nextArchiveSerialNumber(): Long = service.nextAsn()

    override suspend fun upload(
        content: UploadContent,
        metadata: DocumentUpload,
        progress: UploadProgress?,
    ): String {
        val taskId = service.upload(metadata.toMultipart(UploadRequestBody(content, progress), content.fileName))
        if (taskId.isBlank()) throw PaperlessException.InvalidResponse("empty task ID")
        return taskId
    }

    private fun List<NoteDto>.toNotes(): List<Note> = map { it.toModel() }.sortedBy { it.created }
}
