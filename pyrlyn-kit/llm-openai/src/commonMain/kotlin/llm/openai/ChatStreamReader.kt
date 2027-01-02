package llm.openai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import llm.wire.ChatEvent
import llm.wire.Content
import llm.wire.LlmException
import llm.wire.StopReason
import llm.wire.Usage

internal fun JsonObject.obj(name: String) = get(name) as? JsonObject

internal fun JsonObject.array(name: String): List<JsonElement> = (get(name) as? JsonArray).orEmpty()

internal fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull

private fun JsonObject.count(name: String) = (get(name) as? JsonPrimitive)?.longOrNull ?: 0

internal fun parseObject(text: String): JsonObject? =
    try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }

/** Turns the chunks of one streamed answer into events. Tool calls and the end are held until [finish]. */
internal class ChatStreamReader(
    private val apiKey: String?,
) {
    private class Call(
        val index: Int?,
        var id: String,
    ) {
        var name = ""
        val arguments = StringBuilder()
    }

    private val calls = mutableListOf<Call>()
    private var reason: String? = null
    private var refused = false
    private var usage = Usage()

    /** Whether the server has said that nothing more comes. */
    var done = false
        private set

    fun read(data: String): List<ChatEvent> {
        if (data == "[DONE]") done = true
        return if (done) emptyList() else readChunk(data)
    }

    private fun readChunk(data: String): List<ChatEvent> {
        val chunk = parseObject(data) ?: throw LlmException(LlmException.Kind.Protocol, "a chunk of the answer is not a JSON object")
        chunk.error()?.let { throw vendorError(it, status = null, retryAfterMs = null, apiKey = apiKey) }
        chunk.obj("usage")?.let { usage = it.toUsage() }
        val choice = chunk.array("choices").firstOrNull() as? JsonObject
        choice?.text("finish_reason")?.let { reason = it }
        return choice?.obj("delta")?.let { readDelta(it) }.orEmpty()
    }

    /** The end of the answer: its tool calls and how it ended. Fails when the connection closed in the middle. */
    fun finish(): List<ChatEvent> {
        val stop = stopReason(reason ?: throw LlmException(LlmException.Kind.Network, "the answer ended before the model finished"))
        val complete = if (stop == StopReason.ToolUse) calls.mapIndexed { at, call -> toolCall(at, call) } else emptyList()
        return complete + ChatEvent.Finished(stop, usage)
    }

    private fun readDelta(delta: JsonObject): List<ChatEvent> {
        delta.array("tool_calls").forEach { piece -> (piece as? JsonObject)?.let { readCall(it) } }
        val refusal = delta.text("refusal").orEmpty()
        if (refusal.isNotEmpty()) refused = true
        // Two names for the same thing: DeepSeek and vLLM use the first, OpenRouter and Ollama the second.
        val thinking = delta.text("reasoning_content") ?: delta.text("reasoning").orEmpty()
        return buildList {
            if (thinking.isNotEmpty()) add(ChatEvent.ThinkingDelta(thinking))
            (delta.text("content").orEmpty() + refusal).let { if (it.isNotEmpty()) add(ChatEvent.TextDelta(it)) }
        }
    }

    // The first piece of a call has its id and name, the rest only its index. Some compatible servers leave the index out
    // or give every call index 0, so a new id starts a new call too.
    private fun readCall(piece: JsonObject) {
        val index = (piece["index"] as? JsonPrimitive)?.intOrNull
        val id = piece.text("id").orEmpty()
        val open = if (index == null) calls.lastOrNull() else calls.lastOrNull { it.index == index }
        val isNew = open == null || (id.isNotEmpty() && open.id.isNotEmpty() && id != open.id)
        val call = if (isNew) Call(index, id).also { calls += it } else open
        if (call.id.isEmpty()) call.id = id
        val function = piece.obj("function") ?: return
        if (call.name.isEmpty()) call.name = function.text("name").orEmpty()
        call.arguments.append(function.text("arguments").orEmpty())
    }

    private fun toolCall(
        at: Int,
        call: Call,
    ): ChatEvent {
        if (call.name.isEmpty()) throw LlmException(LlmException.Kind.Protocol, "the model called a tool without naming it")
        // A tool without parameters may come with no arguments at all, and a server without ids still needs them matched.
        return ChatEvent.ToolCall(Content.ToolUse(call.id.ifEmpty { "call_$at" }, call.name, call.arguments.toString().ifBlank { "{}" }))
    }

    private fun stopReason(reason: String): StopReason =
        when (reason) {
            "stop", "tool_calls" -> finishedReason()
            "length" -> StopReason.MaxTokens
            "content_filter" -> StopReason.Refused
            else -> StopReason.Other
        }

    // Several compatible servers say "stop" after a tool call, and a refusal ends like any other answer.
    private fun finishedReason(): StopReason =
        when {
            calls.isNotEmpty() -> StopReason.ToolUse
            refused -> StopReason.Refused
            else -> StopReason.EndTurn
        }
}

private fun JsonObject.toUsage() =
    Usage(
        inputTokens = count("prompt_tokens"),
        outputTokens = count("completion_tokens"),
        cachedInputTokens = obj("prompt_tokens_details")?.count("cached_tokens") ?: 0,
    )
