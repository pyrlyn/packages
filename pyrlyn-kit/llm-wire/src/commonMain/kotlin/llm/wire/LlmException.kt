package llm.wire

/**
 * A request the provider did not answer in full. [message] may quote the provider, so show it as foreign text; it never
 * holds the key. [retryAfterMs] is the wait the provider asked for.
 */
class LlmException(
    val kind: Kind,
    message: String,
    val status: Int? = null,
    val retryAfterMs: Long? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Kind(
        /** Whether the same request may succeed later. */
        val retryable: Boolean,
    ) {
        /** The key is missing, wrong or not allowed to do this. */
        Auth(false),

        /** The account has no credit left; waiting does not help. */
        Quota(false),

        RateLimit(true),

        /** The provider is down or overloaded. */
        Server(true),

        /** No response, or the connection broke. */
        Network(true),

        /** The conversation does not fit the model. */
        ContextTooLong(false),

        /** The provider refused the request as it is. */
        BadRequest(false),

        /** The answer does not follow the wire's format. */
        Protocol(false),
    }
}
