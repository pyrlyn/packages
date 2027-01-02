package llm.wire

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SseParserTest {
    private fun parse(
        text: String,
        pieceSize: Int = Int.MAX_VALUE,
    ): List<SseEvent> {
        val parser = SseParser()
        val bytes = text.encodeToByteArray()
        return bytes.indices.step(minOf(pieceSize, bytes.size)).flatMap { at ->
            parser.feed(bytes.copyOfRange(at, minOf(at.toLong() + pieceSize, bytes.size.toLong()).toInt()))
        }
    }

    @Test fun everyCutGivesTheSameEvents() {
        val text = "\uFEFFdata: первый 🙂\r\n\r\nevent: done\rdata:a\rdata: b\r\r: note\n\ndata: c\r\ndata: d\r\n\r\ndata\n\n"
        val expected = listOf(SseEvent("message", "первый 🙂"), SseEvent("done", "a\nb"), SseEvent("message", "c\nd"), SseEvent("message", ""))
        for (size in 1..text.encodeToByteArray().size) assertEquals(expected, parse(text, size), "pieces of $size")
    }

    @Test fun anEventWithoutItsBlankLineIsNotReported() {
        assertEquals(listOf(SseEvent("message", "whole")), parse("data: whole\n\ndata: cut\n"))
    }

    @Test fun anEventWithoutDataIsDroppedWithItsName() {
        assertEquals(listOf(SseEvent("message", "x")), parse("event: ping\nid: 7\n\ndata: x\n\n"))
    }

    @Test fun onlyTheCountedBytesAreRead() {
        assertEquals(listOf(SseEvent("message", "x")), SseParser().feed("data: x\n\ndata: y\n\n".encodeToByteArray(), 9))
    }

    @Test fun anEventTooLargeFailsButManySmallOnesDoNot() {
        val parser = SseParser(maxEvent = 10)
        repeat(20) { assertEquals(1, parser.feed("data: abcd\n\n".encodeToByteArray()).size) }
        val error = assertFailsWith<LlmException> { parser.feed("data: ab\ndata: cd\n".encodeToByteArray()) }
        assertEquals(LlmException.Kind.Protocol, error.kind)
        assertTrue("10 bytes" in error.message.orEmpty())
    }
}
