package pyrlyn.taskboard.rpc

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.Codec

/** The numbers of `error.code`. A board failure also carries its stable [pyrlyn.taskboard.BoardError.code] in `error.data.code`. */
object RpcCode {
    const val PARSE_ERROR = -32700
    const val INVALID_REQUEST = -32600
    const val METHOD_NOT_FOUND = -32601
    const val INVALID_PARAMS = -32602
    const val INTERNAL_ERROR = -32603

    /** `error.code` of each board failure, by its name in `error.data.code`. */
    val board: Map<String, Int> =
        mapOf(
            "not_found" to -32001,
            "conflict" to -32002,
            "claimed" to -32003,
            "key_reused" to -32004,
            "busy" to -32005,
            "remote" to -32006,
            "invalid" to INVALID_PARAMS,
        )
}

/** A failure of the call itself, not of the board. [code] is one of [RpcCode], or null when the connection ended. */
class RpcException(
    val code: Int?,
    message: String,
) : Exception(message)

internal const val VERSION = "2.0"
internal const val CHANGED = "board.changed"

internal fun response(
    id: JsonElement,
    result: JsonElement,
) = buildJsonObject {
    put("jsonrpc", VERSION)
    put("id", id)
    put("result", result)
}

internal fun failure(
    id: JsonElement,
    error: JsonObject,
) = buildJsonObject {
    put("jsonrpc", VERSION)
    put("id", id)
    put("error", error)
}

internal fun rpcError(
    code: Int,
    message: String,
    data: JsonObject? = null,
) = buildJsonObject {
    put("code", code)
    put("message", message)
    data?.let { put("data", it) }
}

/** The codec's error with its code moved into `data`, where a client finds it next to the details. */
internal fun boardError(e: BoardException): JsonObject {
    val details = Codec.errorToJson(e)["data"] as? JsonObject ?: JsonObject(emptyMap())
    return rpcError(RpcCode.board[e.code] ?: RpcCode.INTERNAL_ERROR, e.error.message, JsonObject(mapOf("code" to JsonPrimitive(e.code)) + details))
}

/** The exception a client throws for an `error` object. */
internal fun exceptionOf(error: JsonObject): Exception {
    val message = (error["message"] as? JsonPrimitive)?.content ?: "the server reported an error without a message"
    val data = error["data"] as? JsonObject
    val name = data?.get("code") ?: return RpcException((error["code"] as? JsonPrimitive)?.content?.toIntOrNull(), message)
    val details = JsonObject(data - "code")
    return Codec.errorFromJson(JsonObject(mapOf("code" to name, "message" to JsonPrimitive(message), "data" to details)))
}
