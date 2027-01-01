package pyrlyn.taskboard.rpc

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import pyrlyn.taskboard.PREFIX_MAX
import pyrlyn.taskboard.PRIORITY_MAX
import pyrlyn.taskboard.Rev
import pyrlyn.taskboard.Status

internal fun ref(name: String) = buildJsonObject { put("\$ref", "#/components/schemas/$name") }

internal fun schemaOf(type: String) = buildJsonObject { put("type", type) }

internal fun listOfSchema(items: JsonObject) =
    buildJsonObject {
        put("type", "array")
        put("items", items)
    }

internal fun nullable(schema: JsonObject) = oneOf(schema, schemaOf("null"))

private fun oneOf(vararg schemas: JsonObject) = buildJsonObject { put("oneOf", JsonArray(schemas.toList())) }

/** The OpenRPC description of the server, built from the method table, so the two cannot say different things. */
object OpenRpc {
    private const val API_VERSION = "1.0.0"
    private const val OPENRPC_VERSION = "1.3.2"

    /** What `rpc.discover` answers; `openrpc.json` in this module is the same document. */
    val document: JsonObject by lazy {
        buildJsonObject {
            put("openrpc", OPENRPC_VERSION)
            put(
                "info",
                buildJsonObject {
                    put("title", "pyrlyn-taskboard")
                    put("description", "A task board many clients share without losing each other's work.")
                    put("version", API_VERSION)
                },
            )
            put("methods", JsonArray(Methods.all.map(::method)))
            put(
                "components",
                buildJsonObject {
                    put("schemas", schemas)
                    put("errors", errors)
                },
            )
        }
    }

    private fun method(m: Method) =
        buildJsonObject {
            put("name", m.name)
            put("summary", m.summary)
            put("paramStructure", "by-name")
            put("params", JsonArray(m.params.map(::param)))
            put(
                "result",
                buildJsonObject {
                    put("name", "result")
                    put("schema", m.result)
                },
            )
            if (m.params.isNotEmpty()) put("errors", JsonArray(RpcCode.board.keys.map { buildJsonObject { put("\$ref", "#/components/errors/$it") } }))
        }

    private fun param(p: Param) =
        buildJsonObject {
            put("name", p.name)
            put("summary", p.summary)
            put("required", p.required)
            put("schema", if (p.nullable) nullable(p.type.schema) else JsonObject(p.type.schema + bounds(p.range)))
        }

    private fun bounds(range: LongRange?): Map<String, JsonElement> = if (range == null) emptyMap() else mapOf("minimum" to JsonPrimitive(range.first), "maximum" to JsonPrimitive(range.last))

    private val errorSummaries =
        mapOf(
            "not_found" to "No such task, or in a batch no such `ref`; `data.what` names it.",
            "conflict" to "The task changed; `data.current` is the task now, `data.fields` the clashing fields of a merge.",
            "claimed" to "Another agent holds the task; `data.holder` until `data.until`.",
            "key_reused" to "The idempotency key was used for a different request.",
            "busy" to "The board lock was not free in time; try again.",
            "remote" to "A tracker call failed.",
            "invalid" to "The request is malformed or breaks a rule; the message says which.",
        )

    private val errors =
        JsonObject(
            RpcCode.board.mapValues { (name, code) ->
                buildJsonObject {
                    put("code", code)
                    put("message", errorSummaries.getValue(name))
                    put("data", buildJsonObject { put("code", name) })
                }
            },
        )

    // ---- schemas

    private val text = schemaOf("string")
    private val whole = schemaOf("integer")
    private val flag = schemaOf("boolean")
    private val ids = listOfSchema(ref("TaskId"))
    private val guards = mapOf("if_rev" to nullable(ref("Rev")), "base_rev" to nullable(ref("Rev")))

    /** What a task holds besides its rev; a field at its default is left out. */
    private val task =
        mapOf(
            "id" to ref("TaskId"),
            "title" to text,
            "description" to text,
            "status" to ref("Status"),
            "parent" to ref("TaskId"),
            "created_at" to whole,
            "updated_at" to whole,
            "priority" to ref("Priority"),
            "assignee" to text,
            "blocked_by" to ids,
            "conflicts_with" to ids,
            "parallel" to flag,
            "report" to text,
            "remote" to text,
            "rev" to ref("Rev"),
            "lease" to ref("Lease"),
        )
    private val taskRequired = listOf("id", "title", "status", "created_at", "updated_at", "rev")

    private val card =
        mapOf(
            "id" to ref("TaskId"),
            "title" to text,
            "status" to ref("Status"),
            "priority" to ref("Priority"),
            "parent" to nullable(ref("TaskId")),
            "assignee" to nullable(text),
            "blocked_by" to ids,
            "conflicts_with" to ids,
            "parallel" to flag,
            "ready" to flag,
            "stale" to flag,
            "lease" to nullable(ref("Lease")),
            "rev" to ref("Rev"),
            "remote" to nullable(text),
        )

    private val change =
        mapOf(
            "seq" to whole,
            "at" to whole,
            "actor" to nullable(text),
            "op" to text,
            "id" to ref("TaskId"),
            "rev" to nullable(ref("Rev")),
            "fields" to describe(schemaOf("object"), "Field name to `[old, new]`; null stands for \"not set\"."),
            "external" to describe(flag, "Somebody edited the store directly."),
        )

    private val schemas =
        JsonObject(
            mapOf(
                "TaskId" to pattern("^[A-Za-z]{1,$PREFIX_MAX}[1-9][0-9]*(\\.[1-9][0-9]*){0,2}$"),
                "Rev" to pattern("^[0-9a-f]{${Rev.REV_LENGTH}}$"),
                "Status" to JsonObject(text + ("enum" to JsonArray(Status.entries.map { JsonPrimitive(it.word) }))),
                "Priority" to JsonObject(whole + bounds(0L..PRIORITY_MAX)),
                "Lease" to record(mapOf("agent" to text, "acquired" to whole, "expires" to whole)),
                "Task" to record(task, taskRequired),
                "Shown" to record(task + mapOf("stale" to flag, "subtasks" to ids), taskRequired + listOf("stale", "subtasks")),
                "Card" to record(card),
                "Column" to record(mapOf("status" to ref("Status"), "tasks" to listOfSchema(ref("Card")))),
                "BoardView" to record(mapOf("seq" to whole, "columns" to listOfSchema(ref("Column")), "warnings" to listOfSchema(text))),
                "Result" to record(task + mapOf("changed" to flag, "took_over_from" to text, "conflicts_in_progress" to ids), taskRequired + "changed"),
                "Written" to
                    record(
                        mapOf("results" to listOfSchema(ref("Result")), "seq" to whole, "replayed" to describe(flag, "The idempotency key matched; this is the first answer.")),
                        listOf("results", "seq"),
                    ),
                "Change" to record(change, change.keys - "external"),
                "ChangePage" to
                    record(
                        mapOf(
                            "seq" to whole,
                            "changes" to listOfSchema(ref("Change")),
                            "reset" to describe(flag, "The journal no longer reaches back to `since`; read the board again."),
                        ),
                    ),
                "Subscription" to record(mapOf("subscription" to describe(text, "The name `$CHANGED` notifications and `board.unsubscribe` use."))),
                "ChangedNotification" to
                    describe(
                        record(
                            mapOf(
                                "subscription" to text,
                                "change" to ref("Change"),
                                "reset" to describe(whole, "The journal no longer reached back; read the board again, changes follow from this seq."),
                                "error" to describe(schemaOf("object"), "The subscription ended with this JSON-RPC error."),
                            ),
                            listOf("subscription"),
                        ),
                        "The parameters of the `$CHANGED` notification: one of `change`, `reset` and `error`.",
                    ),
                "Op" to op(),
            ),
        )

    /** The steps of a batch; `ref` stands for a task an earlier `create` of the same batch named. */
    private fun op(): JsonObject {
        val target = mapOf("id" to ref("TaskId"), "ref" to describe(text, "The `ref` of an earlier create."))
        val create =
            mapOf(
                "ref" to nullable(describe(text, "A name for later steps.")),
                "title" to text,
                "description" to nullable(text),
                "parent" to nullable(ref("TaskId")),
                "parent_ref" to nullable(text),
                "priority" to nullable(ref("Priority")),
                "blocked_by" to nullable(ids),
                "conflicts_with" to nullable(ids),
                "parallel" to nullable(flag),
                "remote" to nullable(text),
            )
        val update =
            target +
                Methods["task.update"]!!
                    .params
                    .filter { it.name !in setOf("repo", "id", "key", "actor", "if_rev", "base_rev") }
                    .associate { it.name to nullable(it.type.schema) }
        val move = target + mapOf("status" to ref("Status"), "report" to nullable(text), "force" to nullable(flag))
        val claim = target + mapOf("agent" to text, "lease_s" to nullable(whole))
        val release = target + mapOf("agent" to text, "force" to nullable(flag))
        return oneOf(
            step("create", create, listOf("title")),
            step("update", update),
            step("move", move, listOf("status")),
            step("claim", claim, listOf("agent")),
            step("release", release, listOf("agent")),
        )
    }

    private fun step(
        op: String,
        fields: Map<String, JsonObject>,
        required: List<String> = emptyList(),
    ) = record(mapOf("op" to JsonObject(text + ("const" to JsonPrimitive(op)))) + fields + guards, listOf("op") + required)

    private fun pattern(regex: String) = JsonObject(text + ("pattern" to JsonPrimitive(regex)))

    private fun describe(
        schema: JsonObject,
        text: String,
    ) = JsonObject(schema + ("description" to JsonPrimitive(text)))

    /** An object with exactly these [fields]; all of them are [required] unless named otherwise. */
    private fun record(
        fields: Map<String, JsonObject>,
        required: Collection<String> = fields.keys,
    ) = buildJsonObject {
        put("type", "object")
        put("properties", JsonObject(fields))
        put("required", JsonArray(required.map(::JsonPrimitive)))
        put("additionalProperties", false)
    }
}
