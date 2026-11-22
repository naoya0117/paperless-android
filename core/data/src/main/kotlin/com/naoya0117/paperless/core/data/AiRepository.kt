package com.naoya0117.paperless.core.data

import com.naoya0117.paperless.core.model.AiSuggestions
import com.naoya0117.paperless.core.model.ChatChunk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The AI features of the active account's server. Nothing is cached: whether the server has AI enabled is
 * a server setting that can change after signing in, and both calls run a language model, so their results
 * belong to the moment they were asked for.
 */
@Singleton
class AiRepository
    @Inject
    constructor(
        private val accounts: AccountRepository,
    ) {
        /**
         * Whether the server has its AI features enabled; `false` also when it is too old to say so. Ask
         * before offering any of them.
         *
         * @throws NotSignedInException
         * @throws com.naoya0117.paperless.core.network.PaperlessException e.g. when offline
         */
        suspend fun isEnabled(): Boolean {
            val session = accounts.currentSession() ?: throw NotSignedInException()
            return session.client.server.fetchAiEnabled()
        }

        /**
         * What the server's language model proposes for the document. Takes as long as the model needs.
         *
         * @throws NotSignedInException
         * @see com.naoya0117.paperless.core.network.DocumentsApi.aiSuggestions
         */
        suspend fun suggestions(documentId: Long): AiSuggestions {
            val session = accounts.currentSession() ?: throw NotSignedInException()
            return session.client.documents.aiSuggestions(documentId)
        }

        /**
         * Asks the server's language model about [documentId], or about every document the user may view
         * when it is `null`. The answer arrives piece by piece; collecting stops the request.
         *
         * @throws NotSignedInException
         * @see com.naoya0117.paperless.core.network.DocumentsApi.chat
         */
        fun chat(
            question: String,
            documentId: Long? = null,
        ): Flow<ChatChunk> =
            flow {
                val session = accounts.currentSession() ?: throw NotSignedInException()
                emitAll(session.client.documents.chat(question, documentId))
            }
    }
