package com.naoya0117.paperless.feature.documents

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naoya0117.paperless.core.data.AiRepository
import com.naoya0117.paperless.core.model.ChatChunk
import com.naoya0117.paperless.core.model.ChatReference
import com.naoya0117.paperless.core.model.takeChatQuestion
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A question and the answer to it, which arrives piece by piece. */
data class ChatTurn(
    val question: String,
    /** What of the answer has arrived; empty until the first piece. */
    val answer: String = "",
    /** The documents the answer drew on; they arrive after the text. */
    val references: List<ChatReference> = emptyList(),
    /** The answer failed; asking the same question again replaces this turn's answer. */
    val error: AiError? = null,
)

/** Whether the server can be asked at all, which the screen settles before anything is typed. */
sealed interface ChatAvailability {
    /** No answer yet; the field stays open, since the answer may be slow in coming and usually says yes. */
    data object Checking : ChatAvailability

    data object Available : ChatAvailability

    /** [reason] is why: the server has its AI off, or it could not be asked. */
    data class Unavailable(
        val reason: AiError,
    ) : ChatAvailability
}

data class ChatState(
    /** Oldest first. */
    val turns: List<ChatTurn> = emptyList(),
    /** The turn whose answer is still arriving (a retry is not always the last one); `null` when none is. */
    val answering: Int? = null,
    val input: String = "",
    /** The document asked about, or `null` for every document the user may view. */
    val documentId: Long? = null,
    val availability: ChatAvailability = ChatAvailability.Checking,
) {
    /** Nothing else can be asked while an answer arrives. */
    val streaming: Boolean
        get() = answering != null

    /** Whether a question can be written at all; the field closes once the server is known to refuse. */
    val canAsk: Boolean
        get() = availability !is ChatAvailability.Unavailable

    val canSend: Boolean
        get() = canAsk && !streaming && input.isNotBlank()
}

/**
 * Asking the server's language model about one document or about all of them. Each question stands alone on the
 * server (nothing of the conversation is sent back), so the turns are kept here only to be shown.
 */
@HiltViewModel
class DocumentChatViewModel
    @Inject
    constructor(
        private val ai: AiRepository,
        savedState: SavedStateHandle,
    ) : ViewModel() {
        private val documentId: Long? =
            savedState.get<Long>(DOCUMENT_ID_ARGUMENT)?.takeIf { it != ALL_DOCUMENTS }

        private val mutableState = MutableStateFlow(ChatState(documentId = documentId))
        val state: StateFlow<ChatState> = mutableState.asStateFlow()

        private var answering: Job? = null

        private var checking: Job? = null

        init {
            recheck()
        }

        /**
         * Asks the server whether it offers its AI at all, so that the screen can say so before a question is
         * written rather than after it is sent. Also what the Retry of that message runs again.
         */
        fun recheck() {
            if (checking?.isActive == true) return
            checking =
                viewModelScope.launch {
                    mutableState.update { it.copy(availability = ChatAvailability.Checking) }
                    val availability =
                        try {
                            if (ai.isEnabled()) {
                                ChatAvailability.Available
                            } else {
                                ChatAvailability.Unavailable(AiError.DISABLED)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (
                            @Suppress("TooGenericExceptionCaught") e: Exception,
                        ) {
                            ChatAvailability.Unavailable(e.toAiError())
                        }
                    mutableState.update { it.copy(availability = availability) }
                }
        }

        /**
         * Which answer the state belongs to. Bumped by every new question and by [stop], so that an answer that
         * is on its way out cannot clear the flag of the one that replaced it.
         */
        private var answer = 0

        fun setInput(value: String) {
            // The server rejects anything longer; the field stops there rather than failing later.
            mutableState.update { it.copy(input = value.takeChatQuestion()) }
        }

        /** Asks what was typed. Ignored while an answer is still arriving, or when nothing was typed. */
        fun send() {
            val question = mutableState.value.input.trim()
            if (question.isEmpty() || mutableState.value.streaming || !mutableState.value.canAsk) return
            mutableState.update { it.copy(input = "", turns = it.turns + ChatTurn(question)) }
            ask(mutableState.value.turns.lastIndex)
        }

        /** Asks the question of [index] again, over the answer that failed. */
        fun retry(index: Int) {
            if (mutableState.value.streaming || !mutableState.value.canAsk) return
            val question =
                mutableState.value.turns
                    .getOrNull(index)
                    ?.question ?: return
            mutableState.update { it.withTurn(index) { ChatTurn(question) } }
            ask(index)
        }

        /** Stops the answer on its way; what has arrived stays. */
        fun stop() {
            answer++
            answering?.cancel()
            answering = null
            mutableState.update { it.copy(answering = null) }
        }

        private fun ask(index: Int) {
            val current = ++answer
            mutableState.update { it.copy(answering = index) }
            answering =
                viewModelScope.launch {
                    try {
                        ai.chat(mutableState.value.turns[index].question, documentId).collect { chunk ->
                            mutableState.update { state ->
                                state.withTurn(index) { turn ->
                                    when (chunk) {
                                        is ChatChunk.Text -> turn.copy(answer = turn.answer + chunk.text)
                                        is ChatChunk.References -> turn.copy(references = chunk.documents)
                                    }
                                }
                            }
                        }
                        // An answer settles it, whatever was thought before: the server can be asked.
                        mutableState.update { it.copy(availability = ChatAvailability.Available) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (
                        @Suppress("TooGenericExceptionCaught") e: Exception,
                    ) {
                        val failure = e.toAiError().confirmed()
                        mutableState.update { state -> state.withTurn(index) { it.copy(error = failure) } }
                        // It will answer every other question the same way, so close the field as well.
                        if (failure == AiError.DISABLED) {
                            mutableState.update {
                                it.copy(availability = ChatAvailability.Unavailable(AiError.DISABLED))
                            }
                        }
                    } finally {
                        if (current == answer) mutableState.update { it.copy(answering = null) }
                    }
                }
        }

        /**
         * The chat answers a plain 400 both when AI is switched off and when it does not know the document,
         * and the body saying which is already gone by here. Asking the server settles it; a server that
         * still has AI on means something else went wrong, not that the feature is unavailable.
         */
        private suspend fun AiError.confirmed(): AiError {
            if (this != AiError.DISABLED) return this
            val enabled =
                try {
                    ai.isEnabled()
                } catch (e: CancellationException) {
                    throw e
                } catch (
                    @Suppress("TooGenericExceptionCaught") _: Exception,
                ) {
                    // Could not ask: say that it did not work, never that the server switched the feature off.
                    return AiError.OTHER
                }
            return if (enabled) AiError.OTHER else AiError.DISABLED
        }

        private fun ChatState.withTurn(
            index: Int,
            change: (ChatTurn) -> ChatTurn,
        ): ChatState = copy(turns = turns.mapIndexed { at, turn -> if (at == index) change(turn) else turn })

        companion object {
            const val DOCUMENT_ID_ARGUMENT = "documentId"

            /** The argument's default: every document the user may view, rather than one of them. */
            const val ALL_DOCUMENTS = -1L
        }
    }
