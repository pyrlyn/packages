package llm.openai

import http.HttpHead
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import llm.wire.LlmException
import llm.wire.LlmException.Kind

private const val MAX_MESSAGE = 500
private const val MS_PER_SECOND = 1000

private const val UNAUTHORIZED = 401
private const val PAYMENT_REQUIRED = 402
private const val FORBIDDEN = 403
private const val REQUEST_TIMEOUT = 408
private const val TOO_MANY_REQUESTS = 429
private const val FIRST_SERVER_ERROR = 500

private val QUOTA_CODES = setOf("insufficient_quota", "billing_hard_limit_reached")

/** What a provider says about a failure. */
internal class VendorError(
    val code: String,
    val message: String,
)

/** The `error` of a body or a chunk; some servers write only its text. */
internal fun JsonObject.error(): VendorError? =
    when (val error = get("error")) {
        is JsonObject -> VendorError(error.text("code") ?: error.text("type").orEmpty(), error.text("message").orEmpty())
        is JsonPrimitive -> error.contentOrNull?.let { VendorError("", it) }
        else -> null
    }

/** The failure behind an HTTP answer that is not a success. */
internal fun httpError(
    head: HttpHead,
    body: String,
    apiKey: String?,
): LlmException = vendorError(parseObject(body)?.error() ?: VendorError("", ""), head.status, head.retryAfterMs(), apiKey)

internal fun vendorError(
    error: VendorError,
    status: Int?,
    retryAfterMs: Long?,
    apiKey: String?,
): LlmException {
    val said = error.message.ifEmpty { error.code }
    val safe = if (apiKey.isNullOrEmpty()) said else said.replace(apiKey, "***")
    val what = if (status == null) "the model server failed during the answer" else "the model server answered HTTP $status"
    return LlmException(kind(error.code, status), if (safe.isEmpty()) what else "$what: ${safe.take(MAX_MESSAGE)}", status, retryAfterMs)
}

private fun kind(
    code: String,
    status: Int?,
): Kind =
    when {
        code in QUOTA_CODES || status == PAYMENT_REQUIRED -> Kind.Quota

        code == "context_length_exceeded" -> Kind.ContextTooLong

        code == "rate_limit_exceeded" || status == TOO_MANY_REQUESTS -> Kind.RateLimit

        code == "invalid_api_key" || status == UNAUTHORIZED || status == FORBIDDEN -> Kind.Auth

        // No status: the failure came inside a stream that had begun well, so it is the server's.
        status == null || status == REQUEST_TIMEOUT || status >= FIRST_SERVER_ERROR -> Kind.Server

        else -> Kind.BadRequest
    }

/** The wait asked for in seconds; the date form of the header is ignored. */
private fun HttpHead.retryAfterMs(): Long? =
    header("Retry-After")
        ?.trim()
        ?.toLongOrNull()
        ?.takeIf { it in 0..Int.MAX_VALUE }
        ?.times(MS_PER_SECOND)
