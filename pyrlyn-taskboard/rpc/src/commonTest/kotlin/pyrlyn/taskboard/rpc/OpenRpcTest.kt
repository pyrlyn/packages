package pyrlyn.taskboard.rpc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import pyrlyn.taskboard.Codec
import pyrlyn.taskboard.Status
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class OpenRpcTest {
    private val pretty = Json { prettyPrint = true }

    @Test
    fun theCheckedInDocumentIsTheOneTheServerAnswers() {
        val now = pretty.encodeToString(JsonObject.serializer(), OpenRpc.document)
        assertTrue(now.lines() == checkedInOpenRpc, "openrpc.json is out of date; it must be:\n$now")
    }

    @Test
    fun discoverAnswersTheDocument() =
        linked { client ->
            assertEquals(OpenRpc.document, client.discover())
        }

    @Test
    fun everyReferenceOfTheDocumentResolves() {
        val components = OpenRpc.document["components"] as JsonObject
        val references = Regex("\"#/components/([a-z]+)/([A-Za-z_]+)\"").findAll(OpenRpc.document.toString()).toList()
        assertTrue(references.isNotEmpty())
        for (r in references) assertTrue(r.groupValues[2] in components[r.groupValues[1]] as JsonObject, r.value)
    }

    @Test
    fun theDocumentListsEveryMethodOnce() {
        val names = (OpenRpc.document["methods"] as JsonArray).map { (it as JsonObject).text("name") }
        assertEquals(Methods.all.map { it.name }, names)
        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun theSchemasAreNotEmptyPromises() {
        fun problems(
            schema: String,
            json: String,
        ) = Document.problems(Codec.parse(json), ref(schema))
        assertEquals(emptyList(), problems("TaskId", "\"T12.3\""))
        assertNotEquals(emptyList(), problems("TaskId", "\"12\""))
        assertEquals(emptyList(), problems("Lease", """{"agent":"a","acquired":1,"expires":2}"""))
        assertNotEquals(emptyList(), problems("Lease", """{"agent":"a","acquired":1}"""))
        assertNotEquals(emptyList(), problems("Lease", """{"agent":"a","acquired":1,"expires":2,"more":3}"""))
        assertNotEquals(emptyList(), problems("Priority", "5"))
        assertEquals(emptyList(), problems("Op", """{"op":"claim","agent":"a"}"""))
        assertNotEquals(emptyList(), problems("Op", """{"op":"claim"}"""))
        for (s in Status.entries) assertEquals(emptyList(), Document.problems(JsonPrimitive(s.word), ref("Status")))
    }
}
