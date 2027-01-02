package llm.wire

private const val LF = '\n'.code.toByte()
private const val CR = '\r'.code.toByte()
private const val BOM = "\uFEFF"
private const val DEFAULT_MAX_EVENT = 16 * 1024 * 1024

/** One server-sent event; [name] is "message" when the server gave none. */
data class SseEvent(
    val name: String,
    val data: String,
)

/**
 * Reads server-sent events from bytes cut anywhere, inside a character or between CR and LF included. An event counts
 * once its blank line has come, so one the connection cut short is never reported. An event of more than [maxEvent]
 * bytes fails with [LlmException], which keeps a hostile server from filling the memory.
 */
class SseParser(
    private val maxEvent: Int = DEFAULT_MAX_EVENT,
) {
    private var line = ByteArray(INITIAL_LINE)
    private var lineSize = 0
    private var eventSize = 0
    private var afterCr = false
    private var firstLine = true
    private var name = ""
    private val data = mutableListOf<String>()

    /** Take the first [count] of [bytes] and return the events they complete. */
    fun feed(
        bytes: ByteArray,
        count: Int = bytes.size,
    ): List<SseEvent> {
        val events = mutableListOf<SseEvent>()
        for (i in 0 until count) {
            val byte = bytes[i]
            val endsCrLf = afterCr && byte == LF
            afterCr = byte == CR
            when {
                endsCrLf -> Unit
                byte == LF || byte == CR -> endLine()?.let(events::add)
                else -> append(byte)
            }
        }
        return events
    }

    private fun append(byte: Byte) {
        if (++eventSize > maxEvent) throw LlmException(LlmException.Kind.Protocol, "a server-sent event is larger than $maxEvent bytes")
        if (lineSize == line.size) line = line.copyOf(line.size * 2)
        line[lineSize++] = byte
    }

    private fun endLine(): SseEvent? {
        var text = line.decodeToString(0, lineSize)
        lineSize = 0
        if (firstLine) text = text.removePrefix(BOM)
        firstLine = false
        if (text.isEmpty()) return endEvent()
        val value = text.substringAfter(':', "").removePrefix(" ")
        when (text.substringBefore(':')) {
            "data" -> data += value
            "event" -> name = value
        }
        return null
    }

    private fun endEvent(): SseEvent? {
        val event = if (data.isEmpty()) null else SseEvent(name.ifEmpty { "message" }, data.joinToString("\n"))
        data.clear()
        name = ""
        eventSize = 0
        return event
    }

    private companion object {
        const val INITIAL_LINE = 1024
    }
}
