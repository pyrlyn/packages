package llm.openai

import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import llm.wire.ChatRequest
import llm.wire.Content
import llm.wire.Message
import llm.wire.Role

/** The request body of a streamed Chat Completions call. */
internal fun chatBody(
    request: ChatRequest,
    maxTokensField: String,
): JsonObject =
    buildJsonObject {
        put("model", request.model)
        putJsonArray("messages") {
            request.system?.let { addText("system", it) }
            request.messages.forEach { addMessage(it) }
        }
        // An empty list is an error at OpenAI.
        if (request.tools.isNotEmpty()) {
            putJsonArray("tools") {
                for (tool in request.tools) {
                    addJsonObject {
                        put("type", "function")
                        putJsonObject("function") {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("parameters", tool.schema)
                        }
                    }
                }
            }
        }
        request.maxOutputTokens?.let { put(maxTokensField, it) }
        request.temperature?.let { put("temperature", it) }
        put("stream", true)
        putJsonObject("stream_options") { put("include_usage", true) }
    }

private fun JsonArrayBuilder.addText(
    role: String,
    text: String,
) = addJsonObject {
    put("role", role)
    put("content", text)
}

private fun JsonArrayBuilder.addMessage(message: Message) {
    val text = message.content.filterIsInstance<Content.Text>().joinToString("\n\n") { it.text }
    when (message.role) {
        Role.User -> {
            // Results first: each has to follow the call it answers, before anything else the user says.
            message.content.filterIsInstance<Content.ToolResult>().forEach { addResult(it) }
            if (text.isNotEmpty()) addText("user", text)
        }

        Role.Assistant -> {
            addAssistant(text, message.content.filterIsInstance<Content.ToolUse>())
        }
    }
}

private fun JsonArrayBuilder.addResult(result: Content.ToolResult) =
    addJsonObject {
        put("role", "tool")
        put("tool_call_id", result.id)
        // This wire has no field for a failed call, so the text has to say it.
        put("content", if (result.isError) "Error: ${result.text}" else result.text)
    }

private fun JsonArrayBuilder.addAssistant(
    text: String,
    calls: List<Content.ToolUse>,
) {
    if (text.isEmpty() && calls.isEmpty()) return
    addJsonObject {
        put("role", "assistant")
        put("content", text.ifEmpty { null })
        if (calls.isNotEmpty()) {
            putJsonArray("tool_calls") {
                for (call in calls) {
                    addJsonObject {
                        put("id", call.id)
                        put("type", "function")
                        putJsonObject("function") {
                            put("name", call.name)
                            put("arguments", call.arguments)
                        }
                    }
                }
            }
        }
    }
}
