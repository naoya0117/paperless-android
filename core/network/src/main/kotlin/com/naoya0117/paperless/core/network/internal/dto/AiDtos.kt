package com.naoya0117.paperless.core.network.internal.dto

import com.naoya0117.paperless.core.model.AiSuggestions
import com.naoya0117.paperless.core.model.ChatReference
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * `GET /api/documents/<id>/ai_suggestions/`. The `suggested_*` lists (names the model invented that do
 * not exist on the server yet) are deliberately ignored: nothing can be applied from them.
 */
@Serializable
internal data class AiSuggestionsDto(
    val title: String? = null,
    val correspondents: List<Long> = emptyList(),
    val tags: List<Long> = emptyList(),
    @SerialName("document_types") val documentTypes: List<Long> = emptyList(),
    @SerialName("storage_paths") val storagePaths: List<Long> = emptyList(),
    val dates: List<String> = emptyList(),
)

internal fun AiSuggestionsDto.toModel() =
    AiSuggestions(
        title = title?.ifBlank { null },
        correspondentIds = correspondents,
        tagIds = tags,
        documentTypeIds = documentTypes,
        storagePathIds = storagePaths,
        dates = dates.toLocalDates(),
    )

/** `POST /api/documents/chat/`; `document_id` is omitted when null, which asks across every document. */
@Serializable
internal data class ChatRequestDto(
    val q: String,
    @SerialName("document_id") val documentId: Long? = null,
)

/** The trailer the chat stream ends with; see ChatStream.kt. */
@Serializable
internal data class ChatMetadataDto(
    val references: List<ChatReferenceDto> = emptyList(),
)

@Serializable
internal data class ChatReferenceDto(
    val id: Long,
    val title: String = "",
)

internal fun ChatReferenceDto.toModel() = ChatReference(id = id, title = title)

/** `ui_settings.settings.ai_enabled` (API v10). A missing key means the server has AI turned off. */
internal fun JsonObject?.toAiEnabled(): Boolean = (this?.get("ai_enabled") as? JsonPrimitive)?.booleanOrNull ?: false
