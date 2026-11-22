package com.naoya0117.paperless.feature.documents

import com.naoya0117.paperless.core.data.NotSignedInException
import com.naoya0117.paperless.core.network.PaperlessException

/** Why an AI request failed. The suggestions and the chat fail the same way, so they share this. */
enum class AiError {
    /** The server has its AI features switched off (it answers 400 without saying anything else). */
    DISABLED,

    /** The server's AI is set up wrongly; only an administrator can fix that. */
    MISCONFIGURED,

    /** Not allowed: changing the document for the suggestions, viewing it for the chat. */
    FORBIDDEN,

    /** The account must sign in again. */
    SIGN_IN_REQUIRED,

    /** The language model did not answer in time, as the server itself reported. */
    TIMEOUT,

    /**
     * Nothing came back in time. Unlike [TIMEOUT] this is the device's own clock running out, and a
     * connection that is silently dropped looks exactly like a model that is slow, so neither is named.
     */
    NO_RESPONSE,

    /** The AI backend refused the request (e.g. its own key is wrong). */
    BACKEND,

    /** Offline or the server could not be reached. */
    CONNECTION,
    SERVER,
    OTHER,
}

/** 503 while the language model is asked; the server sends it when the model takes too long. */
private const val MODEL_TIMEOUT = 503

/** A gateway that rejected the request to the model. */
private const val BAD_GATEWAY = 502

/** Not what the server sends for a slow model, but treated the same if a proxy sends it. */
private const val REQUEST_TIMEOUT = 408

/**
 * A reverse proxy gave up waiting for the server. Likelier than 503 in front of a default nginx, whose
 * `proxy_read_timeout` of 60 s is shorter than the 120 s the server gives the model.
 */
private const val GATEWAY_TIMEOUT = 504

/**
 * The reason behind a failed AI call. A plain 400 is how the server says AI is off; it names the field `ai`
 * when the configuration itself is wrong.
 */
internal fun Throwable.toAiError(): AiError =
    when (this) {
        is PaperlessException.Http.BadRequest ->
            when {
                errors.containsKey("ai") -> AiError.MISCONFIGURED
                errors.isEmpty() -> AiError.DISABLED
                else -> AiError.OTHER
            }
        is PaperlessException.Http.Forbidden -> AiError.FORBIDDEN
        is PaperlessException.Http.Unauthorized, is NotSignedInException -> AiError.SIGN_IN_REQUIRED
        // Before the other network failures: a server that drops packets times out while connecting just as
        // a slow model times out while reading, and the exception does not say which happened.
        is PaperlessException.Network.Timeout -> AiError.NO_RESPONSE
        is PaperlessException.Network -> AiError.CONNECTION
        is PaperlessException.Http ->
            when (statusCode) {
                MODEL_TIMEOUT, REQUEST_TIMEOUT, GATEWAY_TIMEOUT -> AiError.TIMEOUT
                BAD_GATEWAY -> AiError.BACKEND
                else -> if (this is PaperlessException.Http.ServerError) AiError.SERVER else AiError.OTHER
            }
        else -> AiError.OTHER
    }

/** The message shown for the error (a string resource). */
internal fun AiError.message(): Int =
    when (this) {
        AiError.DISABLED -> R.string.ai_error_disabled
        AiError.MISCONFIGURED -> R.string.ai_error_misconfigured
        AiError.FORBIDDEN -> R.string.ai_error_forbidden
        AiError.SIGN_IN_REQUIRED -> R.string.ai_error_sign_in
        AiError.TIMEOUT -> R.string.ai_error_timeout
        AiError.NO_RESPONSE -> R.string.ai_error_no_response
        AiError.BACKEND -> R.string.ai_error_backend
        AiError.CONNECTION -> R.string.ai_error_connection
        AiError.SERVER -> R.string.ai_error_server
        AiError.OTHER -> R.string.ai_error_other
    }
