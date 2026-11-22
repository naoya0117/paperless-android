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
import com.naoya0117.paperless.core.model.chatLength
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
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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

    /** Whether the server reports its AI features as on; the chat asks again to read a plain 400. */
    private val aiEnabled = AtomicBoolean(true)

    /** Counted so that a test can tell whether the view model went back to settle what a 400 meant. */
    private val uiSettingsRequests = AtomicInteger(0)

    /** Set to make reading the AI flag fail, e.g. to leave a plain 400 unexplained. */
    private val uiSettingsFailure = AtomicReference<MockResponse?>(null)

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

    /**
     * An answer the connection drops in the middle of. A fixed `Content-Length` makes MockWebServer close
     * the socket halfway through the body, so the first half arrives and the rest never does.
     */
    private fun answerCutInHalf() =
        MockResponse
            .Builder()
            .code(200)
            .addHeader("Content-Type", "text/event-stream")
            .addHeader("X-Api-Version", "10")
            .body(ANSWER)
            .onResponseBody(SocketEffect.CloseSocket())
            .build()

    /** What the server sends when AI is off, or when it does not know the document: a plain 400. */
    private fun plainBadRequest() =
        MockResponse
            .Builder()
            .code(400)
            .body("AI is required for this feature")
            .build()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.url.encodedPath
                    return when {
                        path == "/api/ui_settings/" -> {
                            uiSettingsRequests.incrementAndGet()
                            uiSettingsFailure.get()?.let { return it }
                            json(
                                """{"user": {"id": 3, "username": "alice"},""" +
                                    """ "settings": {"ai_enabled": ${aiEnabled.get()}}}""",
                            )
                        }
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

            // Counted as the server counts: an emoji is one character to it, two UTF-16 units to Kotlin.
            val emoji = "\uD83D\uDCC4"
            viewModel.setInput(emoji.repeat(MAX_CHAT_QUESTION_LENGTH + 100))
            val capped = viewModel.state.value.input
            assertEquals(MAX_CHAT_QUESTION_LENGTH, capped.chatLength())
            assertTrue("a character is never cut in half", capped.endsWith(emoji))

            viewModel.setInput("   ")
            assertFalse(viewModel.state.value.canSend)
            viewModel.send()

            assertEquals(emptyList<String>(), questions)
        }

    @Test
    fun `a partial answer is kept when the stream fails`() =
        runTest {
            signIn()
            chatResponse.set(answerCutInHalf())
            val viewModel = viewModel()

            viewModel.ask("Who sent this?")

            val failed = viewModel.awaitState { !it.streaming }.only
            assertNotNull("the connection dropped mid-answer", failed.error)
            assertTrue(failed.answer, failed.answer.isNotEmpty())
            assertTrue(failed.answer, ANSWER.startsWith(failed.answer))
            assertNotEquals("only part of it arrived", ANSWER, failed.answer)
        }

    @Test
    fun `an answer finishing after it was stopped does not clear the one that replaced it`() =
        runTest {
            signIn()
            chatResponse.set(streamedAnswer(LONG_ANSWER, bytesPerPeriod = 8, periodMillis = 200))
            val viewModel = viewModel()
            viewModel.ask("Summarise it")
            viewModel.awaitState { it.streaming && it.turns[0].answer.isNotEmpty() }

            // Stopped and asked again at once: the first request is still unwinding on its own thread.
            viewModel.stop()
            viewModel.ask("And the total?")
            assertEquals(1, viewModel.state.value.answering)

            // Long enough for the cancelled request to reach its end and try to clear the flag.
            withContext(Dispatchers.Default) { delay(1_000) }
            assertEquals("the stopped answer must not end the one after it", 1, viewModel.state.value.answering)
            assertTrue(
                viewModel.state.value.turns[1]
                    .answer
                    .isNotEmpty(),
            )
            viewModel.stop()
        }

    @Test
    fun `retrying an earlier turn shows its progress there, not on the last one`() =
        runTest {
            signIn()
            chatResponse.set(json("""{"detail": "You do not have permission."}""", code = 403))
            val viewModel = viewModel()
            viewModel.ask("Who sent this?")
            viewModel.awaitState { !it.streaming }
            chatResponse.set(null)
            viewModel.ask("What is the total?")
            viewModel.awaitState { !it.streaming && it.turns[1].answer.isNotEmpty() }

            chatResponse.set(streamedAnswer(LONG_ANSWER, bytesPerPeriod = 8, periodMillis = 200))
            viewModel.retry(0)

            val retrying = viewModel.awaitState { it.turns[0].answer.isNotEmpty() }
            assertEquals(0, retrying.answering)
            assertEquals("the failure is cleared when it is asked again", null, retrying.turns[0].error)
            assertEquals("the later turn is untouched", ANSWER, retrying.turns[1].answer)
            viewModel.stop()
        }

    @Test
    fun `an earlier turn cannot be retried while another answer is arriving`() =
        runTest {
            signIn()
            chatResponse.set(json("""{"detail": "You do not have permission."}""", code = 403))
            val viewModel = viewModel()
            viewModel.ask("Who sent this?")
            viewModel.awaitState { !it.streaming }
            chatResponse.set(streamedAnswer(LONG_ANSWER, bytesPerPeriod = 8, periodMillis = 200))
            viewModel.ask("What is the total?")
            viewModel.awaitState { it.streaming && it.turns[1].answer.isNotEmpty() }

            viewModel.retry(0)

            assertEquals("the arriving answer keeps the turn", 1, viewModel.state.value.answering)
            assertEquals(
                AiError.FORBIDDEN,
                viewModel.state.value.turns[0]
                    .error,
            )
            assertEquals(2, questions.size)
            viewModel.stop()
        }

    @Test
    fun `a plain 400 from a server that still has AI on is not reported as AI being off`() =
        runTest {
            signIn()
            val viewModel = viewModel()
            viewModel.awaitState { it.availability is ChatAvailability.Available }
            chatResponse.set(plainBadRequest())
            // Counted after the screen's own check, so that only what settles the 400 is counted.
            val asked = uiSettingsRequests.get()

            viewModel.ask("Who sent this?")

            // The same 400 means "AI is off" and "no such document"; the server settles which.
            assertEquals(AiError.OTHER, viewModel.awaitState { !it.streaming }.only.error)
            assertTrue(uiSettingsRequests.get() > asked)
        }

    @Test
    fun `a plain 400 from a server with AI switched off is reported as such`() =
        runTest {
            signIn()
            val viewModel = viewModel()
            // The screen opened while the server still had its AI on; it was switched off after that.
            viewModel.awaitState { it.availability is ChatAvailability.Available }
            aiEnabled.set(false)
            chatResponse.set(plainBadRequest())

            viewModel.ask("Who sent this?")

            assertEquals(AiError.DISABLED, viewModel.awaitState { !it.streaming }.only.error)
        }

    @Test
    fun `a plain 400 is not blamed on the server switching AI off when that cannot be checked`() =
        runTest {
            signIn()
            val viewModel = viewModel()
            // Only after the screen's own check: what is being tested is the 400, not the opening check.
            viewModel.awaitState { it.availability is ChatAvailability.Available }
            chatResponse.set(plainBadRequest())
            uiSettingsFailure.set(MockResponse.Builder().code(500).build())

            viewModel.ask("Who sent this?")

            // Saying the feature is switched off would be a guess, and the wrong one if the server is simply
            // unreachable for a moment.
            assertEquals(AiError.OTHER, viewModel.awaitState { !it.streaming }.only.error)
        }

    @Test
    fun `a failure that closed the field sends nothing more, and can be undone on the screen`() =
        runTest {
            signIn()
            val viewModel = viewModel()
            viewModel.awaitState { it.availability is ChatAvailability.Available }
            aiEnabled.set(false)
            chatResponse.set(plainBadRequest())

            viewModel.ask("Who sent this?")

            val closed = viewModel.awaitState { !it.streaming }
            assertEquals(AiError.DISABLED, closed.only.error)
            assertFalse("the field closes once the server says its AI is off", closed.canAsk)

            // Neither the field nor the turn's own Retry may send what the server has said it will refuse.
            // Asserted on what both do before any request goes out, so that nothing here depends on timing.
            viewModel.setInput("And the total?")
            viewModel.send()
            assertEquals("no turn was added", 1, viewModel.state.value.turns.size)
            assertEquals("the question was left in the field", "And the total?", viewModel.state.value.input)

            viewModel.retry(0)
            assertEquals("the failed turn was not asked again", AiError.DISABLED, viewModel.state.value.only.error)

            // Turned back on: the Retry beside the closed field asks again, without leaving the screen.
            aiEnabled.set(true)
            viewModel.recheck()

            assertTrue(viewModel.awaitState { it.availability is ChatAvailability.Available }.canAsk)
        }

    @Test
    fun `a server with its AI on leaves the question field open`() =
        runTest {
            signIn()

            val viewModel = viewModel()

            assertTrue(viewModel.awaitState { it.availability is ChatAvailability.Available }.canAsk)
        }

    @Test
    fun `the screen says the server has its AI off before a question is written`() =
        runTest {
            signIn()
            aiEnabled.set(false)

            val viewModel = viewModel()

            val state = viewModel.awaitState { it.availability is ChatAvailability.Unavailable }
            assertEquals(AiError.DISABLED, (state.availability as ChatAvailability.Unavailable).reason)
            // Taking a question it cannot send is what this is here to stop.
            assertFalse(state.canAsk)
            viewModel.setInput("Who sent this?")
            assertFalse(viewModel.state.value.canSend)
        }

    @Test
    fun `a server that cannot be asked is not reported as having switched AI off, and retrying recovers`() =
        runTest {
            signIn()
            uiSettingsFailure.set(MockResponse.Builder().code(500).build())

            val viewModel = viewModel()

            val stopped = viewModel.awaitState { it.availability is ChatAvailability.Unavailable }
            assertEquals(AiError.SERVER, (stopped.availability as ChatAvailability.Unavailable).reason)
            assertFalse(stopped.canAsk)

            // What the Retry under that message does, once the server can be reached again.
            uiSettingsFailure.set(null)
            viewModel.recheck()

            assertTrue(viewModel.awaitState { it.availability is ChatAvailability.Available }.canAsk)
        }

    @Test
    fun `an answer that comes back empty leaves the turn, so it can be asked again`() =
        runTest {
            signIn()
            chatResponse.set(
                MockResponse
                    .Builder()
                    .code(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .body("")
                    .build(),
            )
            val viewModel = viewModel()

            viewModel.ask("Who sent this?")

            val empty = viewModel.awaitState { !it.streaming }
            assertEquals("", empty.only.answer)
            assertEquals("nothing failed; the server simply said nothing", null, empty.only.error)
            assertEquals(emptyList<ChatReference>(), empty.only.references)

            chatResponse.set(null)
            viewModel.retry(0)

            assertEquals(ANSWER, viewModel.awaitState { !it.streaming && it.only.answer.isNotEmpty() }.only.answer)
        }

    private companion object {
        const val DOCUMENT_ID = 1L
        const val ANSWER = "The invoice was sent by Acme, and it is due at the end of the month."
        val LONG_ANSWER = ANSWER.repeat(8)
    }
}
