package pyrlyn.taskboard.rpc

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Holds messages against the OpenRPC document, with as much of JSON Schema as the document uses. */
internal object Document {
    private val schemas = OpenRpc.document.at("components").at("schemas")
    private val methods = (OpenRpc.document["methods"] as JsonArray).map { it as JsonObject }.associateBy { it.text("name") }

    /** Every keyword the document may use; one that is not listed would be a rule nobody checks. */
    private val keywords =
        setOf("\$ref", "type", "properties", "required", "additionalProperties", "items", "oneOf", "enum", "const", "pattern", "minimum", "maximum", "description")

    fun checkTraffic(
        requests: List<JsonObject>,
        answers: List<JsonObject>,
    ) {
        val sent = requests.associateBy { it["id"] }
        requests.forEach { assertEquals(emptyList(), problemsOfRequest(it), "$it") }
        for (answer in answers) {
            val problems =
                when {
                    answer.textOrNull("method") == CHANGED -> problems(answer.at("params"), ref("ChangedNotification"))
                    "result" in answer -> problems(answer.getValue("result"), resultSchema(sent.getValue(answer["id"]).text("method")))
                    else -> emptyList()
                }
            assertEquals(emptyList(), problems, "$answer")
        }
    }

    fun resultSchema(method: String) = methods.getValue(method).at("result").at("schema")

    fun problemsOfRequest(request: JsonObject): List<String> {
        val params = (methods.getValue(request.text("method"))["params"] as JsonArray).map { it as JsonObject }.associateBy { it.text("name") }
        val given = request.at("params")
        val missing = params.values.filter { it["required"] == JsonPrimitive(true) && it.text("name") !in given }.map { "no ${it.text("name")}" }
        return missing + given.flatMap { (name, value) -> params[name]?.let { problems(value, it.at("schema"), name) } ?: listOf("unknown $name") }
    }

    fun problems(
        value: JsonElement,
        schema: JsonObject,
        at: String = "$",
    ): List<String> {
        assertTrue(keywords.containsAll(schema.keys), "a keyword this check does not know in $schema")
        schema.textOrNull("\$ref")?.let { return problems(value, schemas.at(it.removePrefix("#/components/schemas/")), at) }
        (schema["oneOf"] as? JsonArray)?.let { options ->
            val matching = options.count { problems(value, it as JsonObject, at).isEmpty() }
            return if (matching == 1) emptyList() else listOf("$at matches $matching of ${options.size} schemas: $value")
        }
        if (!hasType(value, schema.text("type"))) return listOf("$at is not ${schema.text("type")}: $value")
        return when (value) {
            is JsonObject -> problemsOfObject(value, schema, at)
            is JsonArray -> (schema["items"] as? JsonObject)?.let { items -> value.flatMapIndexed { i, e -> problems(e, items, "$at[$i]") } }.orEmpty()
            is JsonPrimitive -> problemsOfScalar(value, schema, at)
        }
    }

    private fun hasType(
        value: JsonElement,
        type: String,
    ) = when (type) {
        "object" -> value is JsonObject
        "array" -> value is JsonArray
        "null" -> value is JsonNull
        "string" -> value is JsonPrimitive && value.isString
        "integer" -> value is JsonPrimitive && !value.isString && value.longOrNull != null
        "boolean" -> value is JsonPrimitive && !value.isString && value.booleanOrNull != null
        else -> error("unknown type $type")
    }

    private fun problemsOfObject(
        value: JsonObject,
        schema: JsonObject,
        at: String,
    ): List<String> {
        val properties = schema["properties"] as? JsonObject ?: return emptyList()
        val missing = (schema["required"] as JsonArray).map { (it as JsonPrimitive).content }.filter { it !in value }.map { "$at has no $it" }
        return missing + value.flatMap { (name, field) -> (properties[name] as? JsonObject)?.let { problems(field, it, "$at.$name") } ?: listOf("$at has an unknown $name") }
    }

    private fun problemsOfScalar(
        value: JsonPrimitive,
        schema: JsonObject,
        at: String,
    ): List<String> {
        val number = value.longOrNull
        val fits =
            (schema["enum"] as? JsonArray)?.contains(value) != false &&
                (schema["const"] ?: value) == value &&
                schema.textOrNull("pattern")?.let { Regex(it).matches(value.content) } != false &&
                (number == null || (limit(schema, "minimum") ?: number) <= number && number <= (limit(schema, "maximum") ?: number))
        return if (fits) emptyList() else listOf("$at breaks $schema: $value")
    }

    private fun limit(
        schema: JsonObject,
        name: String,
    ) = (schema[name] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.at(name: String) = getValue(name) as JsonObject
}
