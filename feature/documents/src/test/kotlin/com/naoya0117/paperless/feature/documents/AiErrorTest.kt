package com.naoya0117.paperless.feature.documents

import com.naoya0117.paperless.core.data.NotSignedInException
import com.naoya0117.paperless.core.network.PaperlessException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException

/** Both AI call sites map their failures through this, so the statuses are checked here once. */
class AiErrorTest {
    @Test
    fun `a plain bad request means the server has AI switched off`() {
        assertEquals(AiError.DISABLED, PaperlessException.Http.BadRequest(emptyMap()).toAiError())
    }

    @Test
    fun `a bad request naming the ai field means the configuration is broken`() {
        assertEquals(
            AiError.MISCONFIGURED,
            PaperlessException.Http.BadRequest(mapOf("ai" to listOf("Invalid AI configuration."))).toAiError(),
        )
    }

    @Test
    fun `a bad request about something else is not mistaken for either`() {
        assertEquals(
            AiError.OTHER,
            PaperlessException.Http.BadRequest(mapOf("q" to listOf("This field is required."))).toAiError(),
        )
    }

    @Test
    fun `503 is the slow language model, 502 the backend refusing, other 5xx an ordinary failure`() {
        assertEquals(AiError.TIMEOUT, PaperlessException.Http.ServerError(503).toAiError())
        assertEquals(AiError.BACKEND, PaperlessException.Http.ServerError(502).toAiError())
        assertEquals(AiError.SERVER, PaperlessException.Http.ServerError(500).toAiError())
    }

    @Test
    fun `408 from a proxy is treated as the model taking too long`() {
        assertEquals(AiError.TIMEOUT, PaperlessException.Http.UnexpectedStatus(408).toAiError())
    }

    @Test
    fun `not allowed, signed out and offline each have their own message`() {
        assertEquals(AiError.FORBIDDEN, PaperlessException.Http.Forbidden(null).toAiError())
        assertEquals(AiError.SIGN_IN_REQUIRED, PaperlessException.Http.Unauthorized(null).toAiError())
        assertEquals(AiError.SIGN_IN_REQUIRED, NotSignedInException().toAiError())
        assertEquals(
            AiError.CONNECTION,
            PaperlessException.Network.ConnectionFailed(IOException("down")).toAiError(),
        )
    }

    @Test
    fun `a timeout on the device is told apart from the server reporting a slow model`() {
        // Connecting, writing and reading all time out as this one exception, so the message names neither
        // the model nor the connection.
        assertEquals(
            AiError.NO_RESPONSE,
            PaperlessException.Network.Timeout(InterruptedIOException("timeout")).toAiError(),
        )
        assertEquals(AiError.TIMEOUT, PaperlessException.Http.ServerError(503).toAiError())
    }

    @Test
    fun `anything else falls back`() {
        assertEquals(AiError.OTHER, IllegalStateException("?").toAiError())
    }

    @Test
    fun `every reason has a message`() {
        assertEquals(
            AiError.entries.size,
            AiError.entries
                .map { it.message() }
                .toSet()
                .size,
        )
    }
}
