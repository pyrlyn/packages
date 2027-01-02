// JSON-RPC 2.0 over any Board, without a transport: the method table, the server and client ends of a connection and
// the OpenRPC document. Platform-free; the host moves the messages.

// Common tests cannot read files, so the checked-in document reaches the test that compares it as source.
val openRpcDocument =
    tasks.register("openRpcDocument") {
        val document = layout.projectDirectory.file("openrpc.json").asFile
        val generated = layout.buildDirectory.dir("generated/openrpc/kotlin")
        inputs.file(document).withPropertyName("document").withPathSensitivity(PathSensitivity.NONE)
        outputs.dir(generated).withPropertyName("generated")
        doLast {
            val lines = document.readLines().joinToString("\n") { "        \"" + it.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\"," }
            val target = generated.get().file("CheckedInOpenRpc.kt").asFile
            target.parentFile.mkdirs()
            target.writeText("package pyrlyn.taskboard.rpc\n\ninternal val checkedInOpenRpc: List<String> =\n    listOf(\n$lines\n    )\n")
        }
    }

configure<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension> {
    sourceSets {
        commonMain.dependencies { api(project(":core")) }
        commonTest {
            kotlin.srcDir(openRpcDocument)
            dependencies { implementation(project(":testing")) }
        }
    }
}
