package com.naoya0117.paperless.feature.documents

import androidx.lifecycle.SavedStateHandle
import com.naoya0117.paperless.core.data.AccountRepository
import com.naoya0117.paperless.core.data.AiRepository
import com.naoya0117.paperless.core.data.PaperlessClientFactory
import com.naoya0117.paperless.core.datastore.AccountStore
import com.naoya0117.paperless.core.datastore.SecretCipher
import com.naoya0117.paperless.core.model.AccountTls
import com.naoya0117.paperless.core.model.AuthToken
import com.naoya0117.paperless.core.model.ChatReference
import com.naoya0117.paperless.core.model.MAX_CHAT_QUESTION_LENGTH
import com.naoya0117.paperless.core.testing.TestViewModels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DocumentChatViewModelTest {
    /** Every view model of a test, cleared in tearDown (before Main is reset). */
    private val viewModels = TestViewModels()

    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private lateinit var accounts: AccountRepository

    /** The bodies of the chat requests the server received. */
    private val questions = CopyOnWriteArrayList<String>()

    /** The response to the next chat request; by default the whole answer at once. */
    private val chatResponse = AtomicReference<MockResponse?>(null)

    private object XorCipher : SecretCipher {
        override fun encrypt(plain: ByteArray) = plain.map { (it.toInt() xor 0x33).toByte() }.toByteArray()

        override fun decrypt(encrypted: ByteArray) = encrypt(encrypted)
    }

    private fun json(
        body: String,
        code: Int = 200,
    ) = MockResponse
        .Builder()
        .code(code)
        .addHeader("Content-Type", "application/json")
        .addHeader("X-Api-Version", "10")
        .body(body)
        .build()

    /** The answer text, then the trailer the server appends when the answer drew on documents. */
    private fun answerBody(text: String = ANSWER) =
        text + """${"\n\n"}__PAPERLESS_CHAT_METADATA__{"references": [{"id": 4, "title": "Acme invoice"}]}"""

    /** An answer that takes its time, so that a test can look at it while it is still arriving. */
    private fun streamedAnswer(
        text: String = ANSWER,
        bytesPerPeriod: Long = 16,
        periodMillis: Long = 20,
    ) = MockResponse
        .Builder()
        .code(200)
        .addHeader("Content-Type", "text/event-stream")
        .addHeader("X-Api-Version", "10")
        .chunkedBody(answerBody(text), maxChunkSize = 16)
        .throttleBody(bytesPerPeriod, periodMillis, TimeUnit.MILLISECONDS)
        .build()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.url.encodedPath
                    return when {
                        path == "/api/ui_settings/" ->
                            json("""{"user": {"id": 3, "username": "alice"}, "settings": {"ai_enabled": true}}""")
                        path == "/api/documents/chat/" -> {
                            questions += request.body?.utf8().orEmpty()
                            chatResponse.get() ?: streamedAnswer()
                        }
                        else -> json("""{"count": 0, "next": null, "results": []}""")
                    }
                }
            }
        server.start()
        accounts =
            AccountRepository(
                AccountStore.create(folder.root.resolve("accounts.json"), XorCipher),
                PaperlessClientFactory(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()),
                { error("no client certificates in this test") },
                { },
            )
    }

    @After
    fun tearDown() {
        try {
            viewModels.clear()
        } finally {
            Dispatchers.resetMain()
            server.close()
        }
    }

    private fun viewModel(documentId: Long = DOCUMENT_ID) =
        viewModels.create {
            DocumentChatViewModel(
                AiRepository(accounts),
                SavedStateHandle(mapOf(DocumentChatViewModel.DOCUMENT_ID_ARGUMENT to documentId)),
            )
        }

    private suspend fun signIn() =
        accounts.signInWithToken(server.url("/").toString(), AuthToken("abc"), tls = AccountTls())

    private suspend fun DocumentChatViewModel.awaitState(predicate: (ChatState) -> Boolean): ChatState =
        withContext(Dispatchers.Default.limitedParallelism(1)) { withTimeout(20_000) { state.first(predicate) } }

    private fun DocumentChatViewModel.ask(question: String) {
        setInput(question)
        send()
    }

    private val ChatState.only: ChatTurn get() = turns.single()

    @Test
    fun `an answer arrives piece by piece, with the documents it drew on`() =
        runTest {
            signIn()
            val viewModel = viewModel()

            viewModel.ask("Who sent this?")

            // Seen before it is complete: the text really is appended as it arrives.
            val growing = viewModel.awaitState { it.streaming && it.only.answer.isNotEmpty() }
            assertTrue(growing.only.answer, ANSWER.startsWith(growing.only.answer))

            val done = viewModel.awaitState { !it.streaming }
            assertEquals(ANSWER, done.only.answer)
            assertEquals(listOf(ChatReference(4, "Acme invoice")), done.only.references)
            assertEquals(null, done.only.error)
            assertTrue(questions.single(), questions.single().contains("\"document_id\":$DOCUMENT_ID"))
        }

    @Test
    fun `without a document the question is asked of all of them`() =
        runTest {
            signIn()
            val viewModel = viewModel(DocumentChatViewModel.ALL_DOCUMENTS)

            viewModel.ask("What did I spend on groceries?")
            viewModel.awaitState { !it.streaming && it.only.answer.isNotEmpty() }

            assertEquals(null, viewModel.state.value.documentId)
            assertFalse(questions.single(), questions.single().contains("document_id"))
        }

    @Test
    fun `stopping keeps what has arrived`() =
        runTest {
            signIn()
            chatResponse.set(streamedAnswer(LONG_ANSWER, bytesPerPeriod = 8, periodMillis = 200))
            val viewModel = viewModel()
            viewModel.ask("Summarise it")
            viewModel.awaitState { it.streaming && it.only.answer.isNotEmpty() }

            viewModel.stop()

            val stopped = viewModel.state.value
            assertFalse(stopped.streaming)
            val kept = stopped.only.answer
            assertTrue(kept.isNotEmpty() && LONG_ANSWER.startsWith(kept))
            assertEquals(null, stopped.only.error)
            // Nothing arrives after it was stopped, and the cancelled request reports no failure.
            withContext(Dispatchers.Default) { delay(500) }
            assertEquals(kept, viewModel.state.value.only.answer)
            assertEquals(null, viewModel.state.value.only.error)
            assertFalse(viewModel.state.value.streaming)
        }

    @Test
    fun `nothing can be sent while an answer is arriving`() =
        runTest {
            signIn()
            chatResponse.set(streamedAnswer(LONG_ANSWER, bytesPerPeriod = 8, periodMillis = 200))
            val viewModel = viewModel()
            viewModel.ask("Summarise it")
            // Waiting for the first piece: the request has certainly reached the server by then.
            viewModel.awaitState { it.streaming && it.only.answer.isNotEmpty() }

            viewModel.setInput("And the total?")
            assertFalse(viewModel.state.value.canSend)
            viewModel.send()

            assertEquals(1, viewModel.state.value.turns.size)
            assertEquals(1, questions.size)
            viewModel.stop()
        }

    @Test
    fun `a failed answer is shown with its reason and asked again on retry`() =
        runTest {
            signIn()
            chatResponse.set(json("""{"detail": "You do not have permission."}""", code = 403))
            val viewModel = viewModel()
            viewModel.ask("Who sent this?")
            assertEquals(AiError.FORBIDDEN, viewModel.awaitState { !it.streaming }.only.error)

            chatResponse.set(null)
            viewModel.retry(0)

            val answered = viewModel.awaitState { !it.streaming && it.only.answer.isNotEmpty() }
            assertEquals(null, answered.only.error)
            assertEquals(ANSWER, answered.only.answer)
            assertEquals("the same question, not a new turn", 1, answered.turns.size)
            assertEquals(2, questions.size)
        }

    @Test
    fun `the question cannot be longer than the server accepts, and a blank one is not sent`() =
        runTest {
            signIn()
            val viewModel = viewModel()

            viewModel.setInput("x".repeat(MAX_CHAT_QUESTION_LENGTH + 100))
            assertEquals(MAX_CHAT_QUESTION_LENGTH, viewModel.state.value.input.length)

            viewModel.setInput("   ")
            assertFalse(viewModel.state.value.canSend)
            viewModel.send()

            assertEquals(emptyList<String>(), questions)
        }

    private companion object {
        const val DOCUMENT_ID = 1L
        const val ANSWER = "The invoice was sent by Acme, and it is due at the end of the month."
        val LONG_ANSWER = ANSWER.repeat(8)
    }
}
