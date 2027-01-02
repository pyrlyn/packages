package llm.wire

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class RetryPolicyTest {
    /** Cuts nothing off, so the waits are exact. */
    private object NoJitter : Random() {
        override fun nextBits(bitCount: Int) = 0

        override fun nextLong(until: Long) = 0L
    }

    private val request = ChatRequest("m", listOf(Message(Role.User, "hi")))
    private val finished = ChatEvent.Finished(StopReason.EndTurn, Usage())
    private val policy = RetryPolicy(attempts = 4, firstDelayMs = 100, maxDelayMs = 250)
    private val waits = mutableListOf<Long>()
    private var asked = 0

    private fun error(
        kind: LlmException.Kind,
        retryAfterMs: Long? = null,
    ) = LlmException(kind, "failed", retryAfterMs = retryAfterMs)

    /** Fails [failures] times, after [first] when there is one, then answers. */
    private fun provider(
        failures: Int,
        error: LlmException,
        first: ChatEvent? = null,
    ) = ChatProvider {
        flow {
            first?.let { emit(it) }
            if (asked++ < failures) throw error
            emit(finished)
        }
    }.retrying(policy, NoJitter) { waits += it }

    @Test fun aPassingFailureIsAskedAgainWithGrowingWaits() =
        runBlocking {
            assertEquals(listOf<ChatEvent>(finished), provider(3, error(LlmException.Kind.Server)).stream(request).toList())
            assertEquals(listOf(100L, 200L, 250L), waits)
        }

    @Test fun theLastFailurePassesThrough() =
        runBlocking {
            val error = error(LlmException.Kind.Network)
            assertSame(error, assertFailsWith<LlmException> { provider(9, error).stream(request).toList() })
            assertEquals(4, asked)
        }

    @Test fun aFailureThatWaitingCannotCureIsNotAskedAgain() =
        runBlocking {
            for (kind in LlmException.Kind.entries.filter { !it.retryable }) {
                asked = 0
                assertFailsWith<LlmException> { provider(1, error(kind)).stream(request).toList() }
                assertEquals(1, asked, "$kind")
            }
            assertEquals(emptyList(), waits)
        }

    @Test fun nothingIsAskedAgainOnceAnEventIsOut() =
        runBlocking {
            val seen = mutableListOf<ChatEvent>()
            val provider = provider(1, error(LlmException.Kind.Network), first = ChatEvent.TextDelta("half"))
            assertFailsWith<LlmException> { provider.stream(request).collect { seen += it } }
            assertEquals(listOf<ChatEvent>(ChatEvent.TextDelta("half")), seen)
            assertEquals(1, asked)
        }

    @Test fun theProvidersOwnWaitIsKeptUnlessItIsTooLong() {
        assertEquals(240, policy.delayAfter(1, error(LlmException.Kind.RateLimit, retryAfterMs = 240)))
        assertNull(policy.delayAfter(1, error(LlmException.Kind.RateLimit, retryAfterMs = 251)))
    }

    @Test fun aWaitIsCutByAtMostHalfAndNeverOverflows() {
        val long = RetryPolicy(attempts = 1000, firstDelayMs = 1, maxDelayMs = Long.MAX_VALUE)
        for (attempt in 1..200) {
            val full = long.delayAfter(attempt, error(LlmException.Kind.Server), NoJitter)!!
            val cut = long.delayAfter(attempt, error(LlmException.Kind.Server))!!
            assertEquals(true, cut in full / 2..full, "attempt $attempt: $cut of $full")
        }
    }
}
