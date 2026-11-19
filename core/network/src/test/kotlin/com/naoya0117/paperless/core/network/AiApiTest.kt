package com.naoya0117.paperless.core.network

import com.naoya0117.paperless.core.model.AuthToken
import com.naoya0117.paperless.core.model.ChatChunk
import com.naoya0117.paperless.core.model.ChatReference
import com.naoya0117.paperless.core.model.MAX_CHAT_QUESTION_LENGTH
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

class AiApiTest {
    private val server = MockWebServer()

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.close()

    private fun client() = server.client { PaperlessClientConfig(it, AuthToken("abc")) }

    @Test
    fun `reads the ai suggestions of a document`() =
        runTest {
            server.enqueue(jsonResponse(200, "document_ai_suggestions.json"))

            val suggestions = client().documents.aiSuggestions(7)

            assertEquals("Invoice 2026-04 Contoso", suggestions.title)
            assertEquals(listOf(2L), suggestions.correspondentIds)
            assertEquals(listOf(1L, 3L), suggestions.tagIds)
            assertEquals(listOf(4L), suggestions.documentTypeIds)
            assertEquals(listOf(5L), suggestions.storagePathIds)
            assertEquals(
                "a date the server did not format is dropped",
                listOf(LocalDate.of(2026, 4, 1), LocalDate.of(2026, 4, 15)),
                suggestions.dates,
            )
            assertEquals("/api/documents/7/ai_suggestions/", server.takeRequest().target)
        }

    @Test
    fun `ai suggestion failures are mapped`() =
        runTest {
            // AI turned off: the server answers plain text, so there is nothing to report per field.
            server.enqueue(textResponse(400, "AI is required for this feature"))
            val disabled = assertFailsWith<PaperlessException.Http.BadRequest> { client().documents.aiSuggestions(1) }
            assertTrue(disabled.errors.isEmpty())

            server.enqueue(
                MockResponse
                    .Builder()
                    .code(400)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"ai": ["Invalid AI configuration."]}""")
                    .build(),
            )
            val misconfigured =
                assertFailsWith<PaperlessException.Http.BadRequest> { client().documents.aiSuggestions(1) }
            assertEquals(listOf("Invalid AI configuration."), misconfigured.errors["ai"])

            server.enqueue(textResponse(403, "Insufficient permissions to edit document"))
            assertFailsWith<PaperlessException.Http.Forbidden> { client().documents.aiSuggestions(1) }

            // 502: the model's backend rejected the request. 503: it did not answer in time.
            for (code in listOf(502, 503)) {
                server.enqueue(textResponse(code, "Error running AI suggestions"))
                val failure =
                    assertFailsWith<PaperlessException.Http.ServerError> {
                        client().documents.aiSuggestions(1)
                    }
                assertEquals(code, failure.statusCode)
            }
        }

    @Test
    fun `chat streams the answer and its references`() =
        runTest {
            // The blank line inside the answer must not be mistaken for the start of the trailer.
            val answer = "請求書の合計は 12,345 円です。\n\n詳細は添付をご覧ください。"
            val trailer = "\n\n__PAPERLESS_CHAT_METADATA__{\"references\":[{\"id\":7,\"title\":\"Invoice\"}]}"
            server.enqueue(streamResponse(answer + trailer))

            val chunks = client().documents.chat("合計は？", 7).toList()

            val text = chunks.filterIsInstance<ChatChunk.Text>().joinToString("") { it.text }
            assertEquals(answer, text)
            assertEquals(listOf(ChatReference(7, "Invoice")), (chunks.last() as ChatChunk.References).documents)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/documents/chat/", request.target)
            assertEquals("""{"q":"合計は？","document_id":7}""", request.body?.utf8())
            assertEquals("identity", request.headers["Accept-Encoding"])
        }

    @Test
    fun `chat without a document id omits it and asks across all documents`() =
        runTest {
            server.enqueue(streamResponse("Sorry, I couldn't find any content to answer your question."))

            val chunks = client().documents.chat("Where is my passport?").toList()

            assertEquals(
                "the server reports its own failures as an ordinary answer",
                "Sorry, I couldn't find any content to answer your question.",
                chunks.filterIsInstance<ChatChunk.Text>().joinToString("") { it.text },
            )
            assertTrue(chunks.none { it is ChatChunk.References })
            assertEquals("""{"q":"Where is my passport?"}""", server.takeRequest().body?.utf8())
        }

    @Test
    fun `chat requests nothing before it is collected and maps failures`() =
        runTest {
            server.enqueue(textResponse(400, "AI is required for this feature"))

            val flow = client().documents.chat("Anything?")
            assertEquals(0, server.requestCount)

            val failure = assertFailsWith<PaperlessException.Http.BadRequest> { flow.toList() }
            assertTrue(failure.errors.isEmpty())
        }

    @Test
    fun `chat rejects questions the server would not accept`() =
        runTest {
            for (question in listOf("", "   ", "x".repeat(MAX_CHAT_QUESTION_LENGTH + 1))) {
                assertFailsWith<IllegalArgumentException> { client().documents.chat(question) }
            }
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `the limit counts characters as the server does, not as Kotlin does`() =
        runTest {
            // The server counts code points, Kotlin UTF-16 units: an emoji is one character but two units,
            // so counting units would refuse a question of half the allowed length.
            val emoji = "\uD83D\uDCC4" // 📄
            val allowed = emoji.repeat(MAX_CHAT_QUESTION_LENGTH)
            assertEquals(2 * MAX_CHAT_QUESTION_LENGTH, allowed.length)

            server.enqueue(streamResponse("Yes."))
            val answered = client().documents.chat(allowed).toList()
            assertEquals("Yes.", answered.filterIsInstance<ChatChunk.Text>().joinToString("") { it.text })

            assertFailsWith<IllegalArgumentException> { client().documents.chat(allowed + emoji) }
            assertEquals("nothing is sent for a question the server would refuse", 1, server.requestCount)
        }

    @Test
    fun `cancelling the collector ends the request`() =
        runTest(timeout = 30.seconds) {
            // The server sends half the answer and then stops without closing the socket, so the read
            // blocks for good. Only ending the request on cancellation lets this test finish.
            server.enqueue(
                MockResponse
                    .Builder()
                    .code(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .body("answer ".repeat(100))
                    .onResponseBody(SocketEffect.Stall)
                    .build(),
            )

            val first = client().documents.chat("Anything?").first()

            assertTrue((first as ChatChunk.Text).text.isNotEmpty())
        }

    @Test
    fun `reads whether the server has ai turned on`() =
        runTest {
            server.enqueue(uiSettingsResponse())
            assertFalse(client().server.fetchAiEnabled())

            server.enqueue(uiSettingsWith(""""ai_enabled": true"""))
            assertTrue(client().server.fetchAiEnabled())

            // Older servers do not send the key at all.
            server.enqueue(uiSettingsWith(""""email_enabled": false"""))
            assertFalse(client().server.fetchAiEnabled())
        }

    private fun textResponse(
        code: Int,
        body: String,
    ) = MockResponse
        .Builder()
        .code(code)
        .addHeader("Content-Type", "text/plain")
        .body(body)
        .build()

    /** The chat endpoint streams raw text as `text/event-stream`, without any SSE framing. */
    private fun streamResponse(body: String) =
        MockResponse
            .Builder()
            .code(200)
            .addHeader("Content-Type", "text/event-stream")
            .chunkedBody(body, CHUNK_SIZE)
            .build()

    private fun uiSettingsWith(settings: String) =
        MockResponse
            .Builder()
            .code(200)
            .addHeader("Content-Type", "application/json")
            .body("""{"user": {"id": 3, "username": "alice"}, "settings": {$settings}}""")
            .build()

    private companion object {
        /** Small enough to split the multi-byte characters and the trailer across HTTP chunks. */
        const val CHUNK_SIZE = 16
    }
}
