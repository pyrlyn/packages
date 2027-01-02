package llm.wire

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlin.random.Random

/** How often and how long to wait: [firstDelayMs], doubled each time up to [maxDelayMs], with up to half of it cut at random. */
data class RetryPolicy(
    val attempts: Int = 4,
    val firstDelayMs: Long = 500,
    val maxDelayMs: Long = 30_000,
) {
    init {
        require(attempts >= 1) { "attempts must be at least 1" }
        require(firstDelayMs in 0..maxDelayMs) { "firstDelayMs must be between 0 and maxDelayMs" }
    }

    /**
     * The wait after failed attempt number [attempt] (from 1), or null to give up. A provider's own wait is kept as it is;
     * one longer than [maxDelayMs] gives up, because the person waiting should hear of it instead.
     */
    fun delayAfter(
        attempt: Int,
        error: LlmException,
        random: Random = Random,
    ): Long? {
        val givesUp = attempt >= attempts || !error.kind.retryable
        return if (givesUp) null else (error.retryAfterMs ?: backoff(attempt, random)).takeIf { it <= maxDelayMs }
    }

    private fun backoff(
        attempt: Int,
        random: Random,
    ): Long {
        var delay = firstDelayMs
        repeat(attempt - 1) { delay = if (delay > maxDelayMs / 2) maxDelayMs else delay * 2 }
        return delay - random.nextLong(delay / 2 + 1)
    }
}

/**
 * This provider, asking again when a request fails before its first event. Once an event is out the failure passes
 * through: a second answer would repeat or contradict what the reader has seen.
 */
fun ChatProvider.retrying(
    policy: RetryPolicy = RetryPolicy(),
    random: Random = Random,
    wait: suspend (Long) -> Unit = { delay(it) },
): ChatProvider =
    ChatProvider { request ->
        flow {
            var attempt = 1
            var started = false
            while (true) {
                try {
                    stream(request).collect {
                        started = true
                        emit(it)
                    }
                    return@flow
                } catch (e: LlmException) {
                    wait(policy.delayAfter(attempt++, e, random).takeUnless { started } ?: throw e)
                }
            }
        }
    }
