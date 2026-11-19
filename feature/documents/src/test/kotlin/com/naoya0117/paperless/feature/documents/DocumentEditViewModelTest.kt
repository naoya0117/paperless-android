package com.naoya0117.paperless.feature.documents

import androidx.lifecycle.SavedStateHandle
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.naoya0117.paperless.core.data.AccountRepository
import com.naoya0117.paperless.core.data.AiRepository
import com.naoya0117.paperless.core.data.DocumentRepository
import com.naoya0117.paperless.core.data.LabelRepository
import com.naoya0117.paperless.core.data.PaperlessClientFactory
import com.naoya0117.paperless.core.database.OfflineCache
import com.naoya0117.paperless.core.datastore.AccountStore
import com.naoya0117.paperless.core.datastore.SecretCipher
import com.naoya0117.paperless.core.model.AccountTls
import com.naoya0117.paperless.core.model.AuthToken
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
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DocumentEditViewModelTest {
    /** Every view model of a test, cleared in tearDown (before Main is reset). */
    private val viewModels = TestViewModels()

    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val cache = OfflineCache.inMemory(ApplicationProvider.getApplicationContext(), BundledSQLiteDriver())
    private lateinit var accounts: AccountRepository

    /** The response to the next PATCH; by default the patched document. */
    private val patchResponse = AtomicReference<MockResponse?>(null)

    /** The response to GET of the document; by default [documentJson]. */
    private val getResponse = AtomicReference<MockResponse?>(null)
    private val patches = CopyOnWriteArrayList<String>()

    /** Whether the server reports its AI features as on (`ui_settings.settings.ai_enabled`). */
    private val aiEnabled = AtomicBoolean(false)

    /** The response to GET of the AI suggestions; by default [aiSuggestionsJson]. */
    private val aiResponse = AtomicReference<MockResponse?>(null)

    /** Counted so that a test can wait until the view model has asked whether AI is on. */
    private val uiSettingsRequests = AtomicInteger(0)

    /** Counted so that a test can tell a request that was never sent from one that failed. */
    private val aiRequests = AtomicInteger(0)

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

    private fun documentJson(
        title: String = "Invoice",
        modified: String = "2026-01-01T00:00:00Z",
    ) = """{"id": 1, "title": "$title", "content": "", "created": "2026-01-01", "added": "2026-01-01T00:00:00Z",""" +
        """ "modified": "$modified", "correspondent": 2, "tags": [5], "archive_serial_number": 7,""" +
        """ "custom_fields": [{"field": 9, "value": "kept"}]}"""

    /** The same response, but slow enough to catch the view model while it waits for it. */
    private fun slowly(response: MockResponse) =
        response
            .newBuilder()
            .headersDelay(SETTLE_MILLIS, TimeUnit.MILLISECONDS)
            .build()

    /** A correspondent and a tag the document does not have, a date and a title. */
    private fun aiSuggestionsJson() =
        """{"title": "Acme invoice", "correspondents": [3], "tags": [6], "document_types": [],""" +
            """ "storage_paths": [], "dates": ["2026-02-03"]}"""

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
                            json(
                                """{"user": {"id": 3, "username": "alice"},""" +
                                    """ "settings": {"ai_enabled": ${aiEnabled.get()}}}""",
                            )
                        }
                        path == "/api/documents/1/ai_suggestions/" -> {
                            aiRequests.incrementAndGet()
                            aiResponse.get() ?: json(aiSuggestionsJson())
                        }
                        path == "/api/documents/1/" && request.method == "PATCH" -> {
                            patches += request.body?.utf8().orEmpty()
                            patchResponse.getAndSet(null) ?: json(documentJson("Renamed", "2026-02-01T00:00:00Z"))
                        }
                        path == "/api/documents/1/" -> getResponse.get() ?: json(documentJson())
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
                { cache.clear(it) },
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

    private val savedState = SavedStateHandle(mapOf(DocumentEditViewModel.DOCUMENT_ID_ARGUMENT to 1L))

    private fun viewModel() =
        viewModels.create {
            DocumentEditViewModel(
                DocumentRepository(accounts, cache),
                LabelRepository(accounts, cache),
                AiRepository(accounts),
                savedState,
            )
        }

    private suspend fun signIn() =
        accounts.signInWithToken(server.url("/").toString(), AuthToken("abc"), tls = AccountTls())

    private suspend fun loaded(): DocumentEditViewModel {
        signIn()
        val viewModel = viewModel()
        viewModel.awaitState { it.original != null }
        return viewModel
    }

    private suspend fun DocumentEditViewModel.awaitState(predicate: (EditState) -> Boolean): EditState =
        withContext(Dispatchers.Default.limitedParallelism(1)) { withTimeout(10_000) { state.first(predicate) } }

    @Test
    fun `the form starts with the document's values and nothing to save`() =
        runTest {
            val state = loaded().state.value

            assertEquals(EditForm("Invoice", LocalDate.of(2026, 1, 1), 2, null, null, listOf(5), "7"), state.form)
            assertFalse(state.changed)
            assertFalse(state.canSave)
        }

    @Test
    fun `saving sends only what changed and closes`() =
        runTest {
            val viewModel = loaded()
            viewModel.setTitle("Renamed")
            viewModel.setTags(listOf(5, 6))
            viewModel.setCorrespondent(null)
            assertTrue(viewModel.state.value.canSave)

            viewModel.save()

            assertTrue(viewModel.awaitState { !it.saving }.saved)
            val body = patches.single()
            assertTrue(body, body.contains("\"title\":\"Renamed\""))
            assertTrue(body, body.contains("\"tags\":[5,6]"))
            assertTrue(body, body.contains("\"correspondent\":null"))
            assertFalse("unchanged values are not sent", body.contains("archive_serial_number"))
            assertFalse("custom fields are left alone", body.contains("custom_fields"))
        }

    @Test
    fun `rejected values are shown by field and the input stays`() =
        runTest {
            val viewModel = loaded()
            patchResponse.set(
                json("""{"archive_serial_number": ["Document with this ASN already exists."]}""", code = 400),
            )
            viewModel.setArchiveSerialNumber("8")

            viewModel.save()

            val state = viewModel.awaitState { !it.saving }
            assertEquals(EditError.INVALID, state.error)
            assertEquals(
                listOf("Document with this ASN already exists."),
                state.form.fieldErrors["archive_serial_number"],
            )
            assertEquals("8", state.form.archiveSerialNumber)
            assertFalse(state.saved)
        }

    @Test
    fun `a server failure keeps the input for another try`() =
        runTest {
            val viewModel = loaded()
            patchResponse.set(
                MockResponse
                    .Builder()
                    .code(503)
                    .body("{}")
                    .build(),
            )
            viewModel.setTitle("Renamed")

            viewModel.save()

            val state = viewModel.awaitState { !it.saving }
            assertEquals(EditError.SERVER, state.error)
            assertEquals("Renamed", state.form.title)
            assertTrue(state.canSave)
        }

    @Test
    fun `an empty title or a cleared date cannot be saved, the ASN takes digits only`() =
        runTest {
            val viewModel = loaded()

            viewModel.setTitle(" ")
            assertFalse(viewModel.state.value.canSave)
            viewModel.setTitle("Invoice 2")
            viewModel.setArchiveSerialNumber("12a3")

            assertEquals("123", viewModel.state.value.form.archiveSerialNumber)
            assertTrue(viewModel.state.value.canSave)
        }

    @Test
    fun `an offline copy changed on the server meanwhile is not saved over`() =
        runTest {
            val account = signIn()
            // Cached from a list, then the server cannot be reached while opening the editor.
            val cached = DocumentRepository(accounts, cache).fetch(1)
            cache.documents.replaceList(account.id, "list", listOf(cached), null, Instant.now())
            getResponse.set(
                MockResponse
                    .Builder()
                    .code(503)
                    .body("{}")
                    .build(),
            )
            val viewModel = viewModel()
            assertFalse(viewModel.awaitState { it.original != null }.originalFromServer)
            viewModel.setTitle("Mine")
            // Back online; someone else edited the document.
            getResponse.set(json(documentJson("Theirs", "2026-03-01T00:00:00Z")))

            viewModel.save()

            val state = viewModel.awaitState { !it.saving }
            assertEquals(EditError.CONFLICT, state.error)
            assertEquals(emptyList<String>(), patches)
            assertEquals("Theirs", state.original?.title)
            assertEquals("Mine", state.form.title)
        }

    @Test
    fun `a deleted document cannot be edited from the cache`() =
        runTest {
            signIn()
            getResponse.set(json("""{"detail": "No Document matches the given query."}""", code = 404))

            assertEquals(EditLoadError.NOT_FOUND, viewModel().awaitState { it.loadError != null }.loadError)
        }

    @Test
    fun `editing a field clears its server error`() =
        runTest {
            val viewModel = loaded()
            patchResponse.set(json("""{"title": ["Too long."], "tags": ["Invalid pk."]}""", code = 400))
            viewModel.setTitle("Renamed")
            viewModel.save()
            viewModel.awaitState { !it.saving }

            viewModel.setTitle("Shorter")

            assertEquals(setOf("tags"), viewModel.state.value.form.fieldErrors.keys)
        }

    @Test
    fun `edits survive process death`() =
        runTest {
            val viewModel = loaded()
            viewModel.setTitle("Unsaved")
            viewModel.setTags(listOf(5, 6))

            val restored = viewModel().awaitState { it.original != null }

            assertEquals("Unsaved", restored.form.title)
            assertEquals(listOf(5L, 6L), restored.form.tagIds)
        }

    @Test
    fun `the same ASN written differently is no change`() =
        runTest {
            val viewModel = loaded()

            viewModel.setArchiveSerialNumber("007")

            assertFalse(viewModel.state.value.changed)
        }

    /** Waits until the view model has asked `ui_settings` as well (the sign-in asked it first). */
    private suspend fun awaitAiAsked() =
        withContext(Dispatchers.Default.limitedParallelism(1)) {
            withTimeout(10_000) {
                while (uiSettingsRequests.get() < 2) delay(10)
            }
        }

    @Test
    fun `the AI is offered where the server has it`() =
        runTest {
            aiEnabled.set(true)
            signIn()

            assertTrue(viewModel().awaitState { it.aiAvailable }.aiAvailable)
        }

    @Test
    fun `the AI stays hidden where the server does not have it`() =
        runTest {
            val off = loaded()
            awaitAiAsked()
            // `false` is also the value before the answer arrives, so the answer is given time to be read
            // and then the feature itself is probed: nothing may reach the server.
            withContext(Dispatchers.Default) { delay(SETTLE_MILLIS) }
            assertFalse(off.state.value.aiAvailable)

            off.requestAiSuggestions()

            assertFalse(off.state.value.aiRunning)
            assertEquals(0, aiRequests.get())
        }

    @Test
    fun `only one request to the model runs at a time, and none while saving`() =
        runTest {
            aiEnabled.set(true)
            val viewModel = loaded()
            viewModel.awaitState { it.aiAvailable }
            // Slow enough that the second call lands while the first is still running.
            aiResponse.set(slowly(json(aiSuggestionsJson())))

            viewModel.requestAiSuggestions()
            viewModel.requestAiSuggestions()
            viewModel.awaitState { !it.aiRunning }

            assertEquals("the second call was dropped, not queued", 1, aiRequests.get())

            // Saving holds the document; a proposal applied meanwhile would not be part of what is sent.
            patchResponse.set(slowly(json(documentJson("Renamed", "2026-02-01T00:00:00Z"))))
            viewModel.setTitle("Renamed")
            viewModel.save()
            assertTrue(viewModel.state.value.saving)

            viewModel.requestAiSuggestions()

            assertFalse(viewModel.state.value.aiRunning)
            assertEquals(1, aiRequests.get())
            viewModel.awaitState { !it.saving }
        }

    @Test
    fun `a proposal applies on tap, and tags are added to those already chosen`() =
        runTest {
            aiEnabled.set(true)
            val viewModel = loaded()
            viewModel.awaitState { it.aiAvailable }
            viewModel.requestAiSuggestions()
            val proposed = viewModel.awaitState { it.aiProposals != null }.aiProposals

            assertEquals("Acme invoice", proposed?.title)
            viewModel.setTitle(checkNotNull(proposed).title.orEmpty())
            viewModel.setCorrespondent(proposed.correspondentIds.first())
            viewModel.addSuggestedTag(proposed.tagIds.first())
            viewModel.setCreated(proposed.dates.first())

            val state = viewModel.state.value
            assertEquals("Acme invoice", state.form.title)
            assertEquals(3L, state.form.correspondentId)
            assertEquals("the document's own tag stays", listOf(5L, 6L), state.form.tagIds)
            assertEquals(LocalDate.of(2026, 2, 3), state.form.created)
            // Everything proposed is in the form now, so nothing is left to offer.
            assertTrue(checkNotNull(state.aiProposals).isEmpty)
            assertTrue(state.canSave)
        }

    @Test
    fun `AI switched off on the server is reported as such`() =
        runTest {
            aiEnabled.set(true)
            val viewModel = loaded()
            viewModel.awaitState { it.aiAvailable }
            // How the server says the feature is off: a plain 400, whose body is not DRF's error JSON.
            aiResponse.set(
                MockResponse
                    .Builder()
                    .code(400)
                    .body("AI is not enabled")
                    .build(),
            )

            viewModel.requestAiSuggestions()

            val state = viewModel.awaitState { !it.aiRunning && it.aiError != null }
            assertEquals(AiError.DISABLED, state.aiError)
            assertEquals(null, state.aiSuggestions)
        }

    @Test
    fun `a broken AI configuration is told apart from the feature being off`() =
        runTest {
            aiEnabled.set(true)
            val viewModel = loaded()
            viewModel.awaitState { it.aiAvailable }
            aiResponse.set(json("""{"ai": ["Invalid AI configuration."]}""", code = 400))

            viewModel.requestAiSuggestions()

            assertEquals(
                AiError.MISCONFIGURED,
                viewModel.awaitState { !it.aiRunning && it.aiError != null }.aiError,
            )
        }

    @Test
    fun `a slow language model is not reported as an ordinary server error`() =
        runTest {
            aiEnabled.set(true)
            val viewModel = loaded()
            viewModel.awaitState { it.aiAvailable }
            aiResponse.set(
                MockResponse
                    .Builder()
                    .code(503)
                    .body("{}")
                    .build(),
            )

            viewModel.requestAiSuggestions()

            assertEquals(AiError.TIMEOUT, viewModel.awaitState { !it.aiRunning && it.aiError != null }.aiError)
        }

    private companion object {
        /** How long a response is held back, and how long a test waits for one it expects not to come. */
        const val SETTLE_MILLIS = 500L
    }
}
