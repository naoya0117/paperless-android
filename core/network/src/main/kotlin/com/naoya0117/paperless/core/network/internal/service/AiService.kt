package com.naoya0117.paperless.core.network.internal.service

import com.naoya0117.paperless.core.network.internal.dto.AiSuggestionsDto
import com.naoya0117.paperless.core.network.internal.dto.ChatRequestDto
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Streaming

/** The endpoints that wait for the server's language model; they need a longer read timeout. */
internal interface AiService {
    @GET("api/documents/{id}/ai_suggestions/")
    suspend fun aiSuggestions(
        @Path("id") id: Long,
    ): AiSuggestionsDto

    /**
     * The answer arrives as raw text chunks (`text/event-stream`, but without any SSE framing).
     * `Accept-Encoding: identity` keeps a compressing proxy from holding chunks back.
     *
     * Not a suspending function: only the [Call] can be cancelled while a read on its body blocks.
     */
    @Streaming
    @Headers("Accept-Encoding: identity")
    @POST("api/documents/chat/")
    fun chat(
        @Body body: ChatRequestDto,
    ): Call<ResponseBody>
}
