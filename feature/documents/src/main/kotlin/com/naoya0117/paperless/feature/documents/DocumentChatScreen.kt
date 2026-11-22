package com.naoya0117.paperless.feature.documents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naoya0117.paperless.core.model.ChatReference
import com.naoya0117.paperless.core.model.MAX_CHAT_QUESTION_LENGTH
import com.naoya0117.paperless.core.model.chatLength

/**
 * Asking the server's language model about the open document, or about every document the user may view. The
 * answers arrive piece by piece; the documents an answer drew on are chips below it.
 *
 * @param onOpenDocument opens a document an answer referred to
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentChatScreen(
    onBack: () -> Unit,
    onOpenDocument: (Long) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DocumentChatViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scoped = state.documentId != null
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(if (scoped) R.string.chat_title_document else R.string.chat_title_all))
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.viewer_back),
                        )
                    }
                },
            )
        },
        bottomBar = {
            ChatInput(
                input = state.input,
                canSend = state.canSend,
                canAsk = state.canAsk,
                streaming = state.streaming,
                onChange = viewModel::setInput,
                onSend = viewModel::send,
                onStop = viewModel::stop,
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            val unavailable = (state.availability as? ChatAvailability.Unavailable)?.reason
            when {
                // Said before a question is written rather than after it is sent.
                unavailable != null && state.turns.isEmpty() ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.align(Alignment.Center).padding(32.dp),
                    ) {
                        Text(
                            stringResource(unavailable.message()),
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                        )
                        TextButton(onClick = viewModel::recheck) {
                            Text(stringResource(R.string.documents_retry))
                        }
                    }
                state.turns.isEmpty() ->
                    Text(
                        stringResource(if (scoped) R.string.chat_empty_document else R.string.chat_empty_all),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center).padding(32.dp),
                    )
                else -> Turns(state, viewModel, onOpenDocument)
            }
        }
    }
}

/**
 * The turns, newest at the bottom. Laid out in reverse so that an answer growing at the bottom stays in view
 * without scrolling the list away under the reader.
 */
@Composable
private fun Turns(
    state: ChatState,
    viewModel: DocumentChatViewModel,
    onOpenDocument: (Long) -> Unit,
) {
    val listState = rememberLazyListState()
    // A new question brings the end of the list back into view, even if the reader had scrolled up.
    LaunchedEffect(state.turns.size) { listState.animateScrollToItem(0) }
    LazyColumn(
        state = listState,
        reverseLayout = true,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(
            count = state.turns.size,
            key = { state.turns.lastIndex - it },
        ) { fromEnd ->
            val index = state.turns.lastIndex - fromEnd
            Turn(
                turn = state.turns[index],
                streaming = state.answering == index,
                onRetry = { viewModel.retry(index) },
                onOpenDocument = onOpenDocument,
            )
        }
    }
}

@Composable
private fun Turn(
    turn: ChatTurn,
    streaming: Boolean,
    onRetry: () -> Unit,
    onOpenDocument: (Long) -> Unit,
) {
    val answering = stringResource(R.string.chat_answering)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.align(Alignment.End),
        ) {
            Text(turn.question, Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        }
        // Not a live region: a screen reader would start the answer over at every piece that arrives.
        if (turn.answer.isNotEmpty()) AnswerText(turn.answer)
        when {
            // Below what did arrive: an answer that broke off halfway is still worth reading.
            turn.error != null -> {
                Text(stringResource(turn.error.message()), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = onRetry) { Text(stringResource(R.string.documents_retry)) }
            }
            streaming ->
                CircularProgressIndicator(
                    Modifier.size(20.dp).semantics { contentDescription = answering },
                    strokeWidth = 2.dp,
                )
            // Stopped before the first piece, or the server sent nothing: offer to ask again.
            turn.answer.isEmpty() -> {
                Text(stringResource(R.string.chat_no_answer), color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onRetry) { Text(stringResource(R.string.documents_retry)) }
            }
        }
        if (turn.references.isNotEmpty()) References(turn.references, onOpenDocument)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun References(
    references: List<ChatReference>,
    onOpenDocument: (Long) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(R.string.chat_references),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            references.forEach { reference ->
                val description = stringResource(R.string.chat_open_document, reference.title)
                AssistChip(
                    onClick = { onOpenDocument(reference.id) },
                    label = { Text(reference.title) },
                    modifier = Modifier.semantics { contentDescription = description },
                )
            }
        }
    }
}

/** The question field, above the keyboard; while an answer arrives, the send button stops it instead. */
@Composable
private fun ChatInput(
    input: String,
    canSend: Boolean,
    /** `false` once the server is known to refuse: the field closes rather than taking a question for nothing. */
    canAsk: Boolean,
    streaming: Boolean,
    onChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(tonalElevation = 3.dp) {
        Row(
            // The keyboard and the navigation bar overlap: whichever is taller.
            modifier =
                Modifier
                    .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = onChange,
                enabled = canAsk,
                placeholder = { Text(stringResource(R.string.chat_hint)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                // A long question scrolls inside the field instead of pushing the answers off the screen.
                maxLines = INPUT_MAX_LINES,
                // Only near the limit: the number is noise until it matters.
                supportingText =
                    if (input.chatLength() >= COUNTER_FROM) {
                        {
                            Text(
                                stringResource(R.string.chat_counter, input.chatLength(), MAX_CHAT_QUESTION_LENGTH),
                            )
                        }
                    } else {
                        null
                    },
                modifier = Modifier.weight(1f),
            )
            if (streaming) {
                IconButton(onClick = onStop) {
                    Icon(Icons.Outlined.Stop, contentDescription = stringResource(R.string.chat_stop))
                }
            } else {
                IconButton(onClick = onSend, enabled = canSend) {
                    Icon(
                        Icons.AutoMirrored.Outlined.Send,
                        contentDescription = stringResource(R.string.chat_send),
                    )
                }
            }
        }
    }
}

/** The question field grows with the text up to this, then scrolls: it must not cover the answers. */
private const val INPUT_MAX_LINES = 5

/** How many characters before the limit the counter appears. */
private const val COUNTER_MARGIN = 200

private const val COUNTER_FROM = MAX_CHAT_QUESTION_LENGTH - COUNTER_MARGIN
